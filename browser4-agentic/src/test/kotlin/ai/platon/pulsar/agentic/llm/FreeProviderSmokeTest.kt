package ai.platon.pulsar.agentic.llm

import ai.platon.pulsar.common.config.MutableConfig
import ai.platon.pulsar.external.BrowserChatModel
import ai.platon.pulsar.external.ChatModelFactory
import ai.platon.pulsar.external.ProviderConfigLoader
import dev.langchain4j.agent.tool.ToolSpecification
import dev.langchain4j.data.message.SystemMessage
import dev.langchain4j.data.message.UserMessage
import dev.langchain4j.model.chat.request.ChatRequest
import dev.langchain4j.model.chat.request.json.JsonObjectSchema
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.stream.Stream

/**
 * Smoke tests for the free models listed in Browser4's registry and in the console's
 * picker (`cerebras` and `ollama`).
 *
 * The agent's default path is native tool calling, so "the endpoint answers" is not
 * enough: a model that cannot return a tool call cannot drive a task. Each free model
 * is therefore checked twice — one plain answer, one tool call.
 *
 * These tests talk to real services and are tagged [RequiresAI] + [Slow], so no CI gate
 * runs them. They skip themselves instead of failing when the service is not available
 * (no `CEREBRAS_API_KEY`, no `ollama serve`, or the model is not pulled), which keeps a
 * manual local run honest without making an unconfigured machine red.
 *
 * ```bash
 * ./mvnw test -pl browser4-agentic -Dtest=FreeProviderSmokeTest \
 *   -Dgroups=RequiresAI -Dsurefire.excludedGroups="" -Dsurefire.failIfNoSpecifiedTests=false
 * ```
 */
@Tag("RequiresAI")
@Tag("Slow")
@DisplayName("free provider smoke tests")
class FreeProviderSmokeTest {

    companion object {
        private const val OLLAMA_TAGS_URL = "http://localhost:11434/api/tags"

        /** A local 8B model on CPU can take a minute on the first call. */
        private const val CALL_TIMEOUT_MS = 180_000L

        private lateinit var registryDir: Path
        private lateinit var conf: MutableConfig

        @JvmStatic
        @BeforeAll
        fun installBrowser4Registry() {
            registryDir = Files.createTempDirectory("b4-free-provider-smoke")
            // An explicit override means the shipped catalog is not what the engine
            // reads, so the two free providers may legitimately be absent.
            assumeTrue(
                Browser4ProviderRegistry.install(registryDir) != null,
                "an explicit llm.provider.config.path override is in use; skipping the free provider smoke test"
            )
            conf = MutableConfig(false)
        }

        @JvmStatic
        @AfterAll
        fun removeBrowser4Registry() {
            ChatModelFactory.resetProviders()
            System.clearProperty("llm.provider.config.path")
            registryDir.toFile().deleteRecursively()
        }

        /**
         * Every model the free providers offer in the console's picker.
         *
         * `ollama` entries are skipped per model when it is not pulled, so listing all
         * three documents the supported set without demanding a full model collection.
         */
        @JvmStatic
        fun freeModels(): Stream<Arguments> = Stream.of(
            Arguments.of("cerebras", "gpt-oss-120b"),
            Arguments.of("ollama", "qwen3:8b"),
            Arguments.of("ollama", "qwen3:4b"),
            Arguments.of("ollama", "llama3.2"),
        )
    }

    @ParameterizedTest(name = "{0} / {1}")
    @MethodSource("freeModels")
    @DisplayName("the free model answers a one-line prompt")
    fun freeModelAnswers(provider: String, modelName: String) {
        val model = openModel(provider, modelName)

        val reply = runBlocking {
            withTimeout(CALL_TIMEOUT_MS) {
                model.langChainChat(
                    ChatRequest.builder()
                        .messages(
                            SystemMessage.from("Answer with exactly one word and nothing else."),
                            UserMessage.from("Say pong."),
                        )
                        .build()
                ).aiMessage().text()
            }
        }

        assertFalse(
            reply.isNullOrBlank(),
            "$provider/$modelName returned an empty answer; the provider is reachable but not usable"
        )
    }

    @ParameterizedTest(name = "{0} / {1}")
    @MethodSource("freeModels")
    @DisplayName("the free model calls the tool the agent offers")
    fun freeModelCallsTheOfferedTool(provider: String, modelName: String) {
        val model = openModel(provider, modelName)

        val response = runBlocking {
            withTimeout(CALL_TIMEOUT_MS) {
                model.langChainChat(
                    ChatRequest.builder()
                        .messages(
                            SystemMessage.from("Call the provided tool; do not answer in prose."),
                            UserMessage.from("What is the weather in Paris?"),
                        )
                        .toolSpecifications(weatherTool())
                        .build()
                )
            }
        }

        val calls = response.aiMessage().toolExecutionRequests()
        assertTrue(
            calls.isNotEmpty(),
            "$provider/$modelName answered without a tool call: " +
                "'${response.aiMessage().text()?.take(200)}' — the agent's default path needs native tool calling"
        )
        assertEquals("get_current_weather", calls.first().name())
    }

    /** A one-argument tool: enough to prove the function-calling contract, nothing more. */
    private fun weatherTool(): ToolSpecification = ToolSpecification.builder()
        .name("get_current_weather")
        .description("Return the current weather for a city")
        .parameters(
            JsonObjectSchema.builder()
                .addStringProperty("city", "The city name, e.g. Paris")
                .required(listOf("city"))
                .build()
        )
        .build()

    /**
     * Build the model, skipping the case when its service is not available.
     *
     * The registry entry supplies the protocol and endpoint; a raw `getOrCreate` for a
     * provider the base library does not know would otherwise fall back to the OpenAI
     * endpoint and fail with a misleading error.
     */
    private fun openModel(provider: String, modelName: String): BrowserChatModel {
        val config = ProviderConfigLoader.load(conf).providers
            .firstOrNull { it.providerName == provider }
            ?: error("$provider is missing from Browser4's provider registry")

        val apiKey = if (provider == "ollama") {
            val pulled = ollamaModelNames()
            assumeTrue(pulled != null, "Ollama is not running — start `ollama serve` first")
            assumeTrue(
                modelName in pulled!! || "$modelName:latest" in pulled,
                "model '$modelName' is not pulled — run `ollama pull $modelName` (installed: ${pulled.sorted()})"
            )
            // The local server ignores the key, but the factory refuses to build a
            // client without a usable one (length > 5).
            apiKey(config.apiKeyName) ?: "ollama"
        } else {
            val key = apiKey(config.apiKeyName)
            assumeTrue(!key.isNullOrBlank(), "${config.apiKeyName} is not set")
            key!!
        }

        return ChatModelFactory.getOrCreate(provider, modelName, apiKey, conf)
    }

    private fun apiKey(keyName: String): String? =
        (System.getProperty(keyName) ?: System.getenv(keyName))
            ?.takeIf { it.isNotBlank() && it.length > 5 }

    /** Names pulled into the local Ollama, or `null` when the service is not reachable. */
    private fun ollamaModelNames(): Set<String>? = runCatching {
        val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()
        val request = HttpRequest.newBuilder(URI.create(OLLAMA_TAGS_URL))
            .timeout(Duration.ofSeconds(2))
            .GET()
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "Ollama answered ${response.statusCode()}" }
        Regex("\"name\"\\s*:\\s*\"([^\"]+)\"").findAll(response.body())
            .map { it.groupValues[1] }
            .toSet()
    }.getOrNull()
}
