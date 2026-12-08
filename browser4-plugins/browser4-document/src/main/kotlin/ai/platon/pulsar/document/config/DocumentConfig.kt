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
package ai.platon.pulsar.document.config

import ai.platon.pulsar.common.config.ImmutableConfig

/**
 * Configuration holder for the browser4-document plugin.
 *
 * All properties use the `document.` prefix and are read from [ImmutableConfig].
 *
 * @property maxBytes largest document accepted on disk or over HTTP, in bytes.
 * @property maxChars hard upper bound on extracted text; a single tool call may
 *   only lower it, never raise it.
 * @property timeoutSeconds connect/read budget for `http(s)` sources.
 */
data class DocumentConfig(
    /** Largest document accepted, in bytes (default: 50 MB). */
    val maxBytes: Long = DEFAULT_MAX_BYTES,

    /** Hard upper bound on extracted characters (default: 50,000). */
    val maxChars: Int = DEFAULT_MAX_CHARS,

    /** Connect/read timeout for remote documents, in seconds (default: 60). */
    val timeoutSeconds: Long = DEFAULT_TIMEOUT_SECONDS,
) {
    companion object {
        private const val PREFIX = "document."

        const val DEFAULT_MAX_BYTES: Long = 50L * 1024 * 1024
        const val DEFAULT_MAX_CHARS: Int = 50_000
        const val DEFAULT_TIMEOUT_SECONDS: Long = 60L

        /**
         * Build a [DocumentConfig] from the application configuration.
         *
         * Non-positive values fall back to the defaults instead of disabling a
         * limit: a misconfigured `document.max-bytes=0` must not turn off the
         * size guard.
         */
        fun fromConfig(conf: ImmutableConfig): DocumentConfig {
            val maxBytes = conf.getLong("${PREFIX}max-bytes", DEFAULT_MAX_BYTES)
                .takeIf { it > 0 } ?: DEFAULT_MAX_BYTES
            val maxChars = conf.getInt("${PREFIX}max-chars", DEFAULT_MAX_CHARS)
                .takeIf { it > 0 } ?: DEFAULT_MAX_CHARS
            val timeoutSeconds = conf.getLong("${PREFIX}timeout.seconds", DEFAULT_TIMEOUT_SECONDS)
                .takeIf { it > 0 } ?: DEFAULT_TIMEOUT_SECONDS
            return DocumentConfig(maxBytes, maxChars, timeoutSeconds)
        }
    }
}
