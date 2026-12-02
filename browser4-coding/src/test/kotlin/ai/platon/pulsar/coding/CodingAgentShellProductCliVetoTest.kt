package ai.platon.pulsar.coding

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.nio.file.Path

/**
 * `coding.shell` must not be the way around the agent's browser-channel gate.
 *
 * Origin: a browsing task has to choose the browser channel it drives (`b4.selectChannel`)
 * before `b4.run` may drive one. `coding.shell("browser4-cli goto …")` reached the same CLI
 * with no gate at all. This module cannot depend on the agent that defines the gate, so the
 * shell takes the decision as a callback ([CodingAgentShell.productCliChannelVeto]) and
 * applies it to a literal call of the product's own CLI.
 *
 * Best effort by design: the check sees the program name of a simple command — also inside an
 * inline script body — and nothing behind a script *file*. The last test pins that boundary.
 */
@DisplayName("coding.shell: the product CLI channel veto")
class CodingAgentShellProductCliVetoTest {

    /** Every argument string the veto was asked about, in order. */
    private val judged = mutableListOf<String>()

    /** Refuse `goto …`, let everything else through: enough to tell a refusal from a pass. */
    private val gotoRefusingVeto: (String) -> String? = { args ->
        judged += args
        if (args.startsWith("goto")) "PERMISSION_DENIED | code=CHANNEL_NOT_SELECTED | call b4.selectChannel first" else null
    }

    private fun shell(veto: ((String) -> String?)? = gotoRefusingVeto) = CodingAgentShell(
        baseDir = Path.of(System.getProperty("user.dir")).toAbsolutePath(),
        allowDevTools = true,
        allowExecution = true,
        unrestricted = true,
        productCliChannelVeto = veto,
    )

    @Test
    @DisplayName("a direct browser4-cli call is judged on the arguments after the program name")
    fun directCallIsJudgedOnItsArguments() {
        val s = shell()
        val command = "browser4-cli goto https://example.com"

        assertFalse(s.isAllowed(command), command)
        assertTrue(s.explain(command).contains("CHANNEL_NOT_SELECTED"), s.explain(command))
        // `explain` validates again, so the veto is asked more than once — it must judge the
        // same arguments every time (it is a pure decision, never a one-shot consumer).
        assertEquals(listOf("goto https://example.com"), judged.distinct())
    }

    @Test
    @DisplayName("a call the veto allows runs on")
    fun allowedCallRuns() {
        val s = shell()

        assertTrue(s.isAllowed("browser4-cli discover"), "discover is a read-only probe")
        assertTrue(s.isAllowed("browser4-cli attach --list"), "attach --list is a read-only probe")
        assertEquals(listOf("discover", "attach --list"), judged)
    }

    @Test
    @DisplayName("the program is recognised by any spelling: path, extension, wrapper")
    fun programIsRecognisedByAnySpelling() {
        val s = shell()

        for (program in listOf(
            "browser4-cli",
            "BROWSER4-CLI",
            "browser4-cli.exe",
            "browser4-cli.cmd",
            "\"C:/tools/browser4-cli.exe\"",
            "./target/release/browser4-cli",
            "b4",
            "b4.exe",
            "b4.cmd",
            """D:\bin\b4w.cmd""",
            "b4w",
            "b4w.ps1",
            "./b4w.sh",
        )) {
            val command = "$program goto https://example.com"
            assertFalse(s.isAllowed(command), "unrecognised spelling: $program")
        }
        assertTrue(judged.all { it == "goto https://example.com" }, judged.toString())
    }

    @Test
    @DisplayName("an inline script body that calls the CLI is judged too")
    fun inlineBodyIsJudged() {
        val s = shell()
        val command = """pwsh -NoProfile -Command "browser4-cli goto https://example.com""""

        assertFalse(s.isAllowed(command), command)
        assertTrue(s.explain(command).contains("CHANNEL_NOT_SELECTED"), s.explain(command))
        assertTrue(s.isAllowed("""pwsh -NoProfile -Command "browser4-cli status""""), "a probe inside a body passes")
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    @DisplayName("a loop body the decomposer cannot parse gets the veto at the program position")
    fun handOffLineGetsTheVeto() {
        val s = shell()

        assertNotNull(
            s.handOffVetoViolation("for %f in (1) do browser4-cli goto https://example.com"),
            "the product CLI inside a loop body",
        )
        assertNotNull(
            s.handOffVetoViolation("""for %f in (1) do cmd /c "browser4-cli goto https://example.com""""),
            "the product CLI inside a nested inline body",
        )
        assertNull(
            s.handOffVetoViolation("for %f in (1) do browser4-cli status"),
            "a probe inside a loop body must not be refused",
        )
    }

    @Test
    @DisplayName("the CLI reached through a cmd body is judged as well")
    fun cmdBodyIsJudged() {
        val s = shell()

        // `cmd /c browser4-cli …` reaches the CLI through a nested inline body, which is
        // validated segment by segment like a top-level line.
        assertFalse(s.isAllowed("""cmd /c "browser4-cli goto https://example.com""""))
        assertTrue(judged.contains("goto https://example.com"), judged.toString())
    }

    @Test
    @DisplayName("a script file that calls the CLI is not seen — the documented boundary")
    fun scriptFileIsNotSeen() {
        val s = shell()

        // The body of a script file never reaches the validator, so the veto is not asked.
        assertTrue(s.isAllowed("pwsh -NoProfile -File .b4scratch/drive.ps1"))
        assertTrue(judged.isEmpty(), judged.toString())
    }

    @Test
    @DisplayName("commands that are not the product CLI never reach the veto")
    fun otherCommandsAreNotJudged() {
        val s = shell()

        assertTrue(s.isAllowed("git status"))
        assertTrue(s.isAllowed("browser4-cli-docs --help"), "a look-alike name is another program")
        assertTrue(judged.isEmpty(), judged.toString())
    }

    @Test
    @DisplayName("without a veto the CLI is an ordinary command")
    fun withoutVetoTheCliIsOrdinary() {
        val s = shell(veto = null)

        assertTrue(s.isAllowed("browser4-cli goto https://example.com"))
        assertTrue(s.isAllowed("b4w goto https://example.com"))
    }
}
