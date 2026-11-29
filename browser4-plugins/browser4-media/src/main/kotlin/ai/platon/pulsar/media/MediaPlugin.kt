/**
 * Copyright (c) Vincent Zhang, ivincent.zhang@gmail.com, Platon.AI.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package ai.platon.pulsar.media

import ai.platon.pulsar.common.getLogger
import ai.platon.pulsar.skeleton.plugin.Browser4Plugin
import ai.platon.pulsar.skeleton.plugin.Browser4Version
import ai.platon.pulsar.skeleton.plugin.PluginManifest

/**
 * Main plugin class for browser4-media.
 *
 * Implements the [Browser4Plugin] lifecycle interface, which provides:
 * - A programmatic [PluginManifest] declaring the plugin's identity, dependencies,
 *   and auto-configuration classes.
 * - [onStartup] / [onShutdown] hooks for initialization and cleanup.
 *
 * The plugin is wired into Browser4 via [ai.platon.pulsar.media.config.MediaAutoConfiguration],
 * which implements [ai.platon.pulsar.skeleton.plugin.BrowseEventMount] and
 * [ai.platon.pulsar.skeleton.plugin.ToolMount] to register the browse-phase video detection
 * handler and the `media.*` LLM agent tools respectively.
 */
open class MediaPlugin(
    override val manifest: PluginManifest = classpathManifest() ?: PluginManifest(
        name = "browser4-media",
        version = pluginVersion(),
        sdkVersion = Browser4Version.version,
        description = "Video detection, download and FFmpeg processing for Browser4",
        dependsOn = listOf("browser4-protocol", "browser4-agentic"),
        autoConfigurationClasses = listOf(
            "ai.platon.pulsar.media.config.MediaAutoConfiguration"
        )
    )
) : Browser4Plugin {

    private val logger = getLogger(MediaPlugin::class)

    override fun onStartup() {
        logger.info("browser4-media plugin started (version={})", manifest.version)
    }

    override fun onShutdown() {
        logger.info("browser4-media plugin shutting down")
    }

    companion object {
        private const val MANIFEST_RESOURCE = "/META-INF/browser4-plugin.json"

        /**
         * Read the manifest shipped on the classpath so programmatic and packaged
         * views agree on the same `version` / `sdkVersion`.  Returns null when the
         * resource is unavailable (should not happen inside the plugin's own JAR).
         */
        private fun classpathManifest(): PluginManifest? = try {
            MediaPlugin::class.java.getResourceAsStream(MANIFEST_RESOURCE)
                ?.bufferedReader()
                ?.useLines { it.joinToString("\n") }
                ?.let { ai.platon.pulsar.common.serialize.json.pulsarObjectMapper().readValue(it, PluginManifest::class.java) }
        } catch (_: Throwable) { null }

        /**
         * The plugin's own version, taken from the JAR manifest first
         * (`Implementation-Version` injected by Maven's JAR plugin from
         * `${project.version}`), falling back to the classpath manifest
         * (`browser4-plugin.json`) and then to the host SDK version.
         *
         * Plugins publish to Maven Central on their own cadence (not in lockstep
         * with the host repo bump), so this must not blindly delegate to
         * `Browser4Version.version` — otherwise `plugin list` would report the
         * host version instead of the plugin's release version.
         */
        fun pluginVersion(): String {
            val implementationVersion = MediaPlugin::class.java.`package`?.implementationVersion
            implementationVersion?.takeIf { it.isNotBlank() }?.let { return it }
            classpathManifest()?.version?.takeIf { it.isNotBlank() && !it.startsWith("\${") }?.let { return it }
            return Browser4Version.version
        }
    }
}
