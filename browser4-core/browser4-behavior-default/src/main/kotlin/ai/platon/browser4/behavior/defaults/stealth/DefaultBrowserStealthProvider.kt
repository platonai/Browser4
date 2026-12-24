package ai.platon.browser4.behavior.defaults.stealth

import ai.platon.browser4.behavior.BrowserBehaviorEdition
import ai.platon.browser4.behavior.stealth.BrowserStealthProvider
import ai.platon.browser4.behavior.stealth.DocumentStartScript
import ai.platon.browser4.behavior.stealth.StealthLaunchContext
import ai.platon.browser4.behavior.stealth.StealthLaunchReport
import ai.platon.browser4.behavior.stealth.StealthSessionContext
import ai.platon.browser4.common.B4Constants
import ai.platon.pulsar.common.browser.Browsers
import java.nio.file.Path

/**
 * The community/default browser-stealth policy.
 *
 * It is the behaviour Browser4 has always shipped, now behind the
 * [BrowserStealthProvider] seam, and it deliberately stays small and auditable:
 *
 * 1. **[Browser4UserAgent]** — a headless launch gets the reduced
 *    (`Chrome/<major>.0.0.0`) `--user-agent`, because the stock headless product token
 *    (`HeadlessChrome/...`) is a one-line bot verdict that also contradicts the
 *    `Sec-CH-UA*` client hints the same browser sends. Headed launches are left alone (a
 *    `--user-agent` there only empties the client-hint `fullVersionList`), and an explicit
 *    user agent always wins. The master `browser.stealth.enabled` switch and a
 *    fingerprint-browser channel both suppress this rewrite.
 * 2. **[Browser4Extensions]** — the environment-purity switch: with
 *    `browser.extensions.inherit=false` the launch gets `--disable-extensions`, so the user's
 *    own extensions do not travel into the session profile.
 * 3. **Page-world stealth payload** — [documentStartScripts] returns the guarded payload
 *    (`js/browser4-stealth.js`, this module's own resource) when `browser.stealth.enabled=true`
 *    and the session runs on an ordinary channel; [baselinePageWorldScriptsEnabled] always
 *    returns `false` so the base library's unguarded `js/stealth.js` is never registered.
 *
 * Driver-level layers stay where they are: the base library passes
 * `--disable-blink-features=AutomationControlled` and `Browser4WebDriver` enables focus
 * emulation. The payload is delivered through the provider SPI rather than by shadowing the
 * base library's classpath resource, so no classpath ordering is involved. A professional or
 * custom edition replaces this provider and contributes its own page-world layer through
 * [documentStartScripts].
 *
 * Registered through `META-INF/services/ai.platon.browser4.behavior.stealth.BrowserStealthProvider`,
 * so `browser4-browser` discovers it without a compile-time dependency on this module.
 */
class DefaultBrowserStealthProvider(
    /**
     * Resolves the Chrome binary the reduced user agent is derived from.
     *
     * A supplier rather than a resolved value so the lookup happens per launch (exactly as
     * the pre-module code did) and tests can point it at a fake install layout. The
     * no-argument constructor the ServiceLoader needs is generated because the parameter has
     * a default.
     */
    private val chromeBinary: () -> Path? = { Browsers.searchChromeBinaryOrNull() },
) : BrowserStealthProvider {
    override val id: String = ID
    override val edition: String = BrowserBehaviorEdition.DEFAULT
    override val priority: Int = 0

    /**
     * Apply the two launch-time policies to [StealthLaunchContext.options].
     *
     * Both sub-policies are safe to call more than once per launch: each only changes an
     * option the caller/configuration has not already decided, and each reports whether it
     * changed anything.
     *
     * A fingerprint-browser channel ([B4Constants.stealthAppliesTo]) skips the user-agent
     * rewrite entirely: that browser owns its own fingerprint and its own anti-detection
     * behaviour, so Browser4's reduced agent would only contradict it. The extension policy
     * still applies — it is environment purity, not a stealth patch. An ordinary channel
     * additionally honours `browser.stealth.enabled` inside [Browser4UserAgent].
     */
    override fun applyLaunchOptions(context: StealthLaunchContext): StealthLaunchReport {
        val options = context.options
        val settings = context.settings

        val userAgentApplied = if (B4Constants.stealthAppliesTo(context.channel)) {
            Browser4UserAgent.applyTo(options, settings, chromeBinary())
        } else {
            false
        }
        val extensionsDisabled = Browser4Extensions.applyTo(options, settings)

        return StealthLaunchReport(
            providerId = id,
            edition = edition,
            userAgent = options.userAgent?.takeIf { userAgentApplied },
            extensionsDisabled = extensionsDisabled,
        )
    }

    /**
     * The default edition owns the page-world layer itself through
     * [documentStartScripts], so the base library's unguarded `js/stealth.js` must never be
     * registered — regardless of the master switch or channel.
     */
    override fun baselinePageWorldScriptsEnabled(context: StealthSessionContext): Boolean = false

    /**
     * The guarded page-world stealth payload, delivered when stealth applies to the session.
     *
     * `browser.stealth.enabled=false` and a fingerprint-browser channel
     * ([B4Constants.stealthAppliesTo]) both turn the payload off — those browsers own their
     * fingerprint and anti-detection behaviour, so Browser4 must not stack its patches on top.
     */
    override fun documentStartScripts(context: StealthSessionContext): List<DocumentStartScript> {
        if (!stealthPayloadEnabled(context)) {
            return emptyList()
        }
        return listOf(DocumentStartScript(PAYLOAD_SCRIPT_NAME, stealthPayload))
    }

    private fun stealthPayloadEnabled(context: StealthSessionContext): Boolean {
        val config = context.settings.config
        val enabled = config.getBoolean(B4Constants.STEALTH_ENABLED, B4Constants.STEALTH_ENABLED_DEFAULT)
        if (!enabled) {
            return false
        }
        val channel = config.get(B4Constants.BROWSER_CHANNEL)
        return B4Constants.stealthAppliesTo(channel)
    }

    companion object {
        /** Provider id used by configuration and diagnostics. */
        const val ID: String = "default"

        /** Classpath resource holding the guarded page-world payload (this module). */
        const val STEALTH_PAYLOAD_RESOURCE: String = "/js/browser4-stealth.js"

        /** Script name reported in diagnostics. */
        const val PAYLOAD_SCRIPT_NAME: String = "browser4-stealth"

        private val stealthPayload: String by lazy {
            DefaultBrowserStealthProvider::class.java.getResourceAsStream(STEALTH_PAYLOAD_RESOURCE)
                ?.use { it.readBytes().toString(Charsets.UTF_8) }
                ?: error("Missing stealth payload resource $STEALTH_PAYLOAD_RESOURCE")
        }
    }
}
