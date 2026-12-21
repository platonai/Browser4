/**
 * Copyright (c) Vincent Zhang, iVincent.zhang@gmail.com, Platon.AI.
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
package ai.platon.pulsar.document

import ai.platon.pulsar.common.serialize.json.pulsarObjectMapper
import ai.platon.pulsar.skeleton.plugin.Browser4Version
import ai.platon.pulsar.skeleton.plugin.PluginManifest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Tests for `META-INF/browser4-plugin.json`: the manifest `plugin list` renders
 * and `PluginManager` reads its mount point from.
 */
class DocumentManifestTest {

    @Test
    @DisplayName("the manifest keeps the plugin identity, dependencies and mount point")
    fun testManifestIdentity() {
        val manifest = classpathManifest()
        assertNotNull(manifest, "the plugin manifest must be on the classpath")

        assertEquals("browser4-document", manifest!!.name)
        assertEquals(
            "Parse PDF, Word, Excel, PowerPoint and other documents into text",
            manifest.description
        )
        assertEquals(listOf("browser4-skeleton", "browser4-agentic"), manifest.dependsOn)
        assertEquals(
            listOf("ai.platon.pulsar.document.config.DocumentAutoConfiguration"),
            manifest.autoConfigurationClasses
        )
    }

    @Test
    @DisplayName("the manifest sdkVersion matches the host SDK")
    fun testManifestSdkVersion() {
        val manifest = classpathManifest()
        assertNotNull(manifest, "the plugin manifest must be on the classpath")

        if (!manifest!!.sdkVersion.startsWith("\${")) {
            assertEquals(Browser4Version.version, manifest.sdkVersion)
        }
    }

    private fun classpathManifest(): PluginManifest? =
        DocumentManifestTest::class.java.classLoader.getResourceAsStream("META-INF/browser4-plugin.json")
            ?.use { pulsarObjectMapper().readValue(it, PluginManifest::class.java) }
}
