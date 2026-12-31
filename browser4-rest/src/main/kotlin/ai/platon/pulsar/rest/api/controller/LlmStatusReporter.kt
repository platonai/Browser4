package ai.platon.pulsar.rest.api.controller

import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.external.ChatModelFactory
import ai.platon.pulsar.external.ProviderConfigLoader
import ai.platon.pulsar.external.impl.CachedBrowserChatModel
import ai.platon.pulsar.skeleton.llm.TestChatModelFactory
import java.nio.file.Files

/**
 * Builds the LLM status report served by `GET /api/doctor/llm-status`.
 *
 * The report answers two different questions, and keeps them apart on purpose:
 *
 * 1. *Is an LLM configured?* — decided by [ChatModelFactory], exactly as it is for
 *    every LLM-backed command.
 * 2. *Which provider will the requests actually go to?* — the provider the engine
 *    itself would select (Browser4 ships its own registry, so the order is not the
 *    base library's built-in one), the model the client will request, and the
 *    configuration key that supplied the API key.
 *
 * The report also lists every configured key with its source, the providers that
 * were not selected, and the effective multi-key policy, so selection is explicit
 * and diagnosable without relying on documentation.
 *
 * Kept free of Spring so that it can be unit tested directly.
 */
object LlmStatusReporter {
    private const val LLM_PROVIDER_MULTI_KEY_POLICY = "llm.provider.multi-key-policy"
    private const val MULTI_KEY_POLICY_PRIORITY = "priority"

    /** A key that is set, and where it was set. */
    private data class ConfiguredKey(val key: String, val source: String, val usable: Boolean)

    /** Value of the `detectedVia` field when keys come from more than one kind of source. */
    const val SOURCE_MULTIPLE = "multiple"

    const val SOURCE_ENV = "env"
    const val SOURCE_SYSTEM_PROPERTY = "system_property"
    const val SOURCE_CONFIGURATION = "configuration"

    /**
     * The backend is running against the file-backed test LLM
     * ([ai.platon.pulsar.skeleton.llm.TestChatModelFactory]).
     *
     * It is a real LLM path — no provider key is involved — so the report must
     * name it. The e2e harness gates every mock-LLM scenario on this exact
     * value: reporting `null` here made all of them look like "no LLM
     * configured" and skip themselves.
     */
    const val SOURCE_TEST_FILE_BACKED = "test_file_backed"

    /** The generic legacy key, checked after every provider key — same order as the SDK. */
    private val LEGACY_API_KEY_NAMES = listOf("LLM_API_KEY")

    /** Provider key names in detection order, plus the generic legacy key. */
    private fun candidateKeyNames(): List<String> {
        val supported = runCatching { ChatModelFactory.SUPPORTED_API_KEY_NAMES }
            .getOrElse { emptyList() }
        return (supported + LEGACY_API_KEY_NAMES).distinct()
    }

    /**
     * Where [keyName] is set: a JVM system property, an environment variable, or a
     * configuration file.
     *
     * Both the provider spelling (`OPENAI_API_KEY`) and the property spelling
     * (`openai.api.key`) are honored, because the SDK accepts either.
     */
    private fun sourceOf(keyName: String): String = when {
        !System.getProperty(keyName).isNullOrBlank() -> SOURCE_SYSTEM_PROPERTY
        !System.getenv(keyName).isNullOrBlank() -> SOURCE_ENV
        else -> SOURCE_CONFIGURATION
    }

    /** The provider keys that are set, in detection order. */
    private fun configuredKeys(conf: ImmutableConfig, keyNames: List<String>): List<ConfiguredKey> {
        return keyNames.mapNotNull { key ->
            val value = runCatching { conf[key] }.getOrNull() ?: return@mapNotNull null
            ConfiguredKey(key, sourceOf(key), value.isNotBlank())
        }
    }

    /**
     * The model the SDK would request, read back from the client it builds.
     *
     * This is the ground truth for "where do my requests go?": it distinguishes
     * `deepseek-v4-flash` (the DeepSeek default that won the race) from the model
     * configured for another provider.  Failures are reported as `null` rather
     * than failing the whole status report.
     */
    private fun activeModel(conf: ImmutableConfig): Map<String, Any?>? = runCatching {
        val model = ChatModelFactory.getOrCreateOrNull(conf) ?: return@runCatching null
        val langchainModel = (model as? CachedBrowserChatModel)?.langchainModel ?: return@runCatching null
        val modelName = runCatching { langchainModel.defaultRequestParameters().modelName() }.getOrNull()
            ?: return@runCatching null
        mapOf("model" to modelName, "client" to langchainModel.javaClass.simpleName)
    }.getOrNull()

    /** Whether the SDK skips [keyName] because its provider is on the deny list. */
    private fun isDenied(keyName: String, conf: ImmutableConfig): Boolean =
        runCatching { ChatModelFactory.isProviderDenied(keyName, conf) }.getOrDefault(false)

    /**
     * The user-editable configuration file.
     *
     * A client can then print the *writable* path instead of a directory the user has
     * to fill in themselves — the difference between "configure your key" and
     * "put it here".  Both the loaded copy and the inert template are reported, so a
     * client can also say "a template is waiting to be enabled".
     */
    private fun configFile(): Map<String, Any?> {
        val enabled = LlmConfigTemplate.enabledPath()
        val available = LlmConfigTemplate.availablePath()
        return linkedMapOf(
            "enabledPath" to enabled.toAbsolutePath().toString(),
            "enabledPathDisplay" to LlmConfigTemplate.displayPath(enabled),
            "availablePathDisplay" to LlmConfigTemplate.displayPath(available),
            "enabledExists" to Files.exists(enabled),
            "availableExists" to Files.exists(available),
        )
    }

    /**
     * Build the status report for [conf].
     *
     * @param conf The configuration the backend actually uses for LLM calls.
     * @return A JSON-serializable report.  The fields `configured`, `detectedVia`,
     *         `foundEnvVars`, `foundProperties`, `keyPrefixes` and `message` are
     *         unchanged for existing clients; `configuredKeys`, `emptyKeys`,
     *         `selectedKey`, `selectedBy`, `multipleProviders`, `warning`,
     *         `activeModel` and `providers` are additions.
     */
    fun report(conf: ImmutableConfig): Map<String, Any?> {
        val keyNames = candidateKeyNames()
        val present = configuredKeys(conf, keyNames)
        val usable = present.filter { it.usable }
        val emptyKeys = present.filterNot { it.usable }.map { it.key }
        // The file-backed test LLM bypasses provider keys entirely (the factory
        // hands out a scripted model), so it must be reported before the keys.
        val testLlmEnabled = runCatching { TestChatModelFactory.isEnabled() }.getOrDefault(false)

        // Denied providers never win the auto-detection race, so they must not be
        // reported as the selected key either.
        val competing = usable.filterNot { isDenied(it.key, conf) }
        val multiKeyPolicy = conf[LLM_PROVIDER_MULTI_KEY_POLICY]?.trim()?.lowercase()
            ?.takeIf { it.isNotBlank() } ?: MULTI_KEY_POLICY_PRIORITY

        val factorySaysConfigured = runCatching { ChatModelFactory.isModelConfigured(conf, verbose = false) }
            .getOrElse { competing.isNotEmpty() }

        // Keep the historical generosity: a key present in the backend environment
        // counts as configured even when the factory cannot build a client with it.
        val configured = testLlmEnabled || factorySaysConfigured || usable.isNotEmpty()

        val explicitProvider = runCatching { conf["llm.provider"] }.getOrNull()
            ?.trim()?.takeIf { it.isNotBlank() && !it.equals("auto", ignoreCase = true) }

        // The effective selection, resolved by the engine itself: unlike
        // SUPPORTED_API_KEY_NAMES (the base library's built-in order) it honors an
        // external registry — Browser4 ships its own provider list — the deny list
        // and `llm.provider`.
        val selectionResult = runCatching { ChatModelFactory.describeActiveProvider(conf) }
        val selection = selectionResult.getOrNull()
        val configurationError = selectionResult.exceptionOrNull()?.message
        val selectedKey = selection?.takeIf { !it.explicit }?.apiKeyName
        val selectedBy = when {
            explicitProvider != null -> "llm.provider=$explicitProvider"
            selection == null && competing.size > 1 && multiKeyPolicy == "error" ->
                "llm.provider.multi-key-policy=error"
            else -> "auto-detection"
        }
        val detectedVia = when {
            testLlmEnabled -> SOURCE_TEST_FILE_BACKED
            present.isEmpty() -> null
            else -> present.map { it.source }.distinct().let { sources ->
                if (sources.size == 1) sources.first() else SOURCE_MULTIPLE
            }
        }

        val message = if (configured) {
            null
        } else {
            "LLM is not configured, you can only use non-LLM commands. " +
                "X-SQL is still available. " +
                "It is highly recommended to set OPENROUTER_API_KEY or other LLM keys to enable LLM features."
        }

        return linkedMapOf(
            "configured" to configured,
            "detectedVia" to detectedVia,
            "foundEnvVars" to present.filter { it.source == SOURCE_ENV }.map { it.key },
            "foundProperties" to present.filter { it.source == SOURCE_SYSTEM_PROPERTY }.map { it.key },
            "configuredKeys" to present.map { mapOf("key" to it.key, "source" to it.source) },
            "keySources" to present.associate { it.key to it.source },
            "emptyKeys" to emptyKeys,
            "selectedKey" to selectedKey,
            "selectedProvider" to selection?.provider,
            "selectedApiKey" to selection?.apiKeyName,
            "ignoredApiKeys" to (selection?.otherConfiguredApiKeyNames ?: emptyList()),
            "selectedBy" to selectedBy,
            "multiKeyPolicy" to multiKeyPolicy,
            "multipleProviders" to (competing.size > 1),
            "configurationError" to configurationError,
            "warning" to warning(competing, emptyKeys, explicitProvider, selectedKey, multiKeyPolicy, configurationError),
            "activeModel" to if (configured) activeModel(conf) else null,
            "providers" to providers(conf),
            "configFile" to configFile(),
            "keyPrefixes" to listOf("OPENROUTER", "DEEPSEEK", "VOLCENGINE", "OPENAI", "TRUSTEDROUTER"),
            "message" to message,
        )
    }

    /**
     * Per-provider API key availability.
     *
     * The model pickers in the console let a user choose a model from any provider,
     * and a pick whose provider has no key only fails later, when the task starts.
     * This list lets a client say so up front — naming the key to set — instead of
     * letting the run die with "LLM API key is not configured".
     *
     * The catalog and its aliases come from the registry the engine itself reads
     * (`providers.json`), so a provider added there is reported without a second list
     * to maintain.  A provider counts as configured when its canonical key — or any
     * alias of it, e.g. `KIMI_API_KEY` for `moonshot` — holds a non-blank value.
     */
    private fun providers(conf: ImmutableConfig): List<Map<String, Any?>> = runCatching {
        val registry = ProviderConfigLoader.load(conf)
        val aliasesByProvider = registry.aliases.entries.groupBy({ it.value }, { it.key })
        registry.providers.map { provider ->
            val aliasKeys = aliasesByProvider[provider.providerName].orEmpty().sorted()
            val configuredKey = (listOf(provider.apiKeyName) + aliasKeys)
                .firstOrNull { !conf[it].isNullOrBlank() }
            linkedMapOf(
                "provider" to provider.providerName,
                "apiKeyName" to provider.apiKeyName,
                "aliasKeyNames" to aliasKeys,
                "configured" to (configuredKey != null),
                "configuredKey" to configuredKey,
            )
        }
    }.getOrElse { emptyList() }

    /** A human-readable explanation of the routing that is about to happen, or `null`. */
    private fun warning(
        usable: List<ConfiguredKey>,
        emptyKeys: List<String>,
        explicitProvider: String?,
        selectedKey: String?,
        multiKeyPolicy: String,
        configurationError: String?,
    ): String? {
        val issues = mutableListOf<String>()

        if (!configurationError.isNullOrBlank()) {
            issues += "LLM provider configuration error: $configurationError"
        }

        if (emptyKeys.isNotEmpty()) {
            issues += "These provider keys are set but empty, and are ignored: " +
                emptyKeys.joinToString(", ") + ". Remove the unused lines."
        }

        if (usable.size > 1 && explicitProvider == null && multiKeyPolicy != "error") {
            issues += "Several LLM providers are configured: " + usable.joinToString(", ") { it.key } +
                " (using " + (selectedKey ?: usable.first().key) + "). Set llm.provider=<provider> " +
                "to choose explicitly, set llm.provider.multi-key-policy=error to fail instead, " +
                "or add an unused provider to llm.provider.deny.list."
        }

        return issues.takeIf { it.isNotEmpty() }?.joinToString(" ")
    }
}
