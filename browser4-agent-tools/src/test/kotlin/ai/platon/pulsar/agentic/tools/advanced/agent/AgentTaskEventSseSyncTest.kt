package ai.platon.pulsar.agentic.tools.advanced.agent

import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The console follows the step stream by registering one SSE listener per event name, so an
 * event type the engine publishes but `agent.js` does not register is silently dropped from the
 * live view — no error, no row, nothing to notice.
 *
 * This test is the cross-layer guard: every `AgentTaskEvent.TYPE_*` value must appear in the
 * console's `SSE_EVENT_TYPES` list, with the deliberate exceptions named and justified below.
 * The reverse direction is checked too, so a renamed type cannot leave a dead listener behind.
 */
@DisplayName("console SSE event registration stays in sync with the engine's event types")
@Tag("Fast")
class AgentTaskEventSseSyncTest {

    /**
     * Engine event types the console deliberately does not register.
     *
     * `skill.summarize` is emitted *after* `task.done`. `task.done` is a terminal event for the
     * server-side stream (`CommandEvents.TERMINAL_EVENT_TYPES`): the stream completes right after
     * it, so a later event can never reach a live subscription. Registering it would look like
     * support that cannot work; the step is still persisted and readable from the REST history.
     */
    private val intentionallyUnstreamed = mapOf(
        "skill.summarize" to "emitted after the terminal task.done frame; the live stream has ended",
    )

    @Test
    @DisplayName("every published event type is registered for the console, minus the documented exceptions")
    fun everyPublishedTypeIsRegistered() {
        val declared = eventTypesDeclaredInKotlin()
        val registered = consoleEventTypes()

        val missing = declared - registered
        assertEquals(
            intentionallyUnstreamed.keys,
            missing,
            "the console drops these event types silently (register them in " +
                "static/agent.js SSE_EVENT_TYPES, or document the exemption in this test): " +
                missing.sorted(),
        )
        // A single source of truth both ways: a listener for a type the engine no longer emits
        // is dead weight, and usually means the constant was renamed on one side only.
        assertTrue(registered - declared == emptySet<String>(), "listeners with no event type: ${registered - declared}")
    }

    @Test
    @DisplayName("the documented exemption still names a type the engine publishes")
    fun theExemptionDoesNotRot() {
        val declared = eventTypesDeclaredInKotlin()
        for ((type, why) in intentionallyUnstreamed) {
            assertTrue(type in declared, "$type is exempted but no longer published — drop the entry ($why)")
        }
    }

    /** Every `const val TYPE_* = "…"` in `AgentTaskEvents.kt`, read from this module's source. */
    private fun eventTypesDeclaredInKotlin(): Set<String> {
        val source = moduleSource("AgentTaskEvents.kt")
        return TYPE_CONSTANT.findAll(Files.readString(source))
            .map { it.groupValues[1] }
            .toSet()
            .also { assertTrue(it.size > 20, "parsed too few event types (${it.size}) from $source") }
    }

    /** The string literals of `const SSE_EVENT_TYPES = [ … ]` in the console script. */
    private fun consoleEventTypes(): Set<String> {
        val script = repoFile("browser4-rest/src/main/resources/static/agent.js")
        val block = SSE_ARRAY.find(Files.readString(script))?.groupValues?.get(1)
            ?: fail("no `const SSE_EVENT_TYPES = [ … ];` block in $script")
        return QUOTED.findAll(block).map { it.groupValues[1] }.toSet()
    }

    private fun moduleSource(fileName: String): Path {
        val here = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        val candidates = listOf(
            here.resolve("src/main/kotlin/ai/platon/pulsar/agentic/tools/advanced/agent/$fileName"),
            here.resolve("browser4-agent-tools/src/main/kotlin/ai/platon/pulsar/agentic/tools/advanced/agent/$fileName"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: fail("cannot find $fileName from $here — run this test from the module or the repo root")
    }

    /**
     * A repo-relative file, found by walking up from the working directory.
     *
     * Maven runs a module's tests with `user.dir` at the module directory, while an IDE may use
     * the repo root: both are covered without hardcoding one.
     */
    private fun repoFile(relative: String): Path {
        var dir: Path? = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null) {
            val candidate = dir.resolve(relative)
            if (candidate.exists()) return candidate
            dir = dir.parent
        }
        fail("cannot find $relative in any parent of the working directory — this check needs the full repo")
    }

    private companion object {
        val TYPE_CONSTANT = Regex("""const val TYPE_[A-Z0-9_]+ = "([^"]+)"""")
        val SSE_ARRAY = Regex("""const SSE_EVENT_TYPES = \[(.*?)];""", RegexOption.DOT_MATCHES_ALL)
        val QUOTED = Regex("""'([^']+)'""")
    }
}
