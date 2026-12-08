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
package ai.platon.pulsar.document.config

import ai.platon.pulsar.agentic.tools.ToolMount
import ai.platon.pulsar.agentic.tools.builtin.ToolExecutor
import ai.platon.pulsar.common.config.MutableConfig
import ai.platon.pulsar.common.getLogger
import ai.platon.pulsar.document.service.DocumentParseService
import ai.platon.pulsar.document.tools.DocumentToolExecutor
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Lazy

/**
 * Spring Boot auto-configuration for the browser4-document plugin.
 *
 * Creates the document parser and its tool executor, and implements [ToolMount]
 * so [ai.platon.pulsar.boot.plugin.PluginManager] registers the `document`
 * domain in [ai.platon.pulsar.agentic.tools.CustomToolRegistry].
 *
 * Enabled by default. Disable with `document.enabled=false`.
 */
@AutoConfiguration
@ConditionalOnProperty(name = ["document.enabled"], havingValue = "true", matchIfMissing = true)
@Lazy
open class DocumentAutoConfiguration(
    private val applicationContext: ApplicationContext,
) : ToolMount {

    private val logger = getLogger(DocumentAutoConfiguration::class)

    override fun getToolExecutors(): List<ToolExecutor> {
        return try {
            listOf(applicationContext.getBean("documentToolExecutor") as ToolExecutor)
        } catch (e: Exception) {
            logger.warn("Failed to get documentToolExecutor for mount: {}", e.message)
            emptyList()
        }
    }

    @Bean(name = ["documentConfig"])
    @ConditionalOnMissingBean(name = ["documentConfig"])
    open fun documentConfig(conf: MutableConfig): DocumentConfig {
        return DocumentConfig.fromConfig(conf)
    }

    @Bean(name = ["documentParseService"])
    @ConditionalOnMissingBean(name = ["documentParseService"])
    open fun documentParseService(documentConfig: DocumentConfig): DocumentParseService {
        return DocumentParseService(documentConfig)
    }

    @Bean(name = ["documentToolExecutor"])
    @ConditionalOnMissingBean(name = ["documentToolExecutor"])
    open fun documentToolExecutor(documentParseService: DocumentParseService): DocumentToolExecutor {
        return DocumentToolExecutor(documentParseService)
    }
}
