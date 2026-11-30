package ai.platon.pulsar.rest.api.controller

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * Contract tests for the static agent console page (`static/agent.html`).
 *
 * The page is plain HTML + JavaScript with no build step and no external assets,
 * so these tests guard the two things that would silently break it: the page
 * being dropped from the packaged resources, and it calling an endpoint that no
 * longer exists. They read the resource as Spring Boot serves it, not the source
 * tree, so packaging is covered too.
 */
class AgentConsolePageTest {

    private val html: String by lazy {
        val stream = checkNotNull(javaClass.getResourceAsStream("/static/agent.html")) {
            "agent.html must be packaged under src/main/resources/static"
        }
        stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    @Test
    @DisplayName("the console page is a single self-contained document")
    fun consolePageIsSelfContained() {
        assertTrue(html.contains("<!DOCTYPE html>"), "must be a standalone document")
        assertTrue(html.contains("lang=\"zh-CN\""), "the page speaks to terminal users in Chinese")

        assertFalse(
            Regex("""<script[^>]+src\s*=""").containsMatchIn(html),
            "no external script: the page must work offline and without a CDN"
        )
        assertFalse(
            Regex("""<link[^>]+href\s*=""").containsMatchIn(html),
            "no external stylesheet or icon"
        )
        assertFalse(html.contains("@import"), "no imported CSS")
        assertFalse(
            Regex("""url\(\s*['"]?https?://""").containsMatchIn(html),
            "no remote backgrounds/fonts"
        )
    }

    @Test
    @DisplayName("the console page drives the documented command endpoints")
    fun consolePageUsesTheCommandEndpoints() {
        listOf(
            "/api/commands/plain?async=true&sessionId=",
            "/events/stream",
            "/events?after=",
            "/input",
            "/cancel",
            "/result?sessionId=",
            "/stats?sessionId=",
            "/status?sessionId=",
        ).forEach { endpoint ->
            assertTrue(html.contains(endpoint), "agent.html no longer calls $endpoint")
        }
    }

    @Test
    @DisplayName("the console page exposes the controls a terminal user needs")
    fun consolePageExposesTheCoreControls() {
        listOf(
            "taskInput",      // the task text
            "submitBtn",      // start / send
            "followupToggle", // keep it for the next stop instead of mid-run
            "followupLabel",  // the switch spells out which delivery is armed
            "cancelBtn",      // stop
            "steps",          // live step log
            "runPanel",       // the collapsible execution panel
            "runToggle",      // collapse / expand it
            "resultCard",     // the payoff
        ).forEach { id ->
            assertTrue(html.contains("id=\"$id\""), "missing control #$id")
        }
        assertTrue(html.contains("agent run -i"), "the page explains what it mirrors")
        // The mid-run delivery switch is only readable if the page says what the two
        // deliveries do: steer corrects the step in flight, follow-up waits for it to end.
        assertTrue(
            html.contains("纠正当前步骤") && html.contains("等这一步做完再继续"),
            "the follow-up switch must explain both deliveries in visible text"
        )
        // The primary action is an arrow-only button now: the words moved to its accessible
        // name, and the composer's visible hint strip (Ctrl+Enter / 写得越具体…) was removed.
        assertTrue(html.contains("aria-label=\"开始任务\""), "the arrow keeps a readable accessible name")
        assertFalse(html.contains("id=\"tips\""), "the rotating hint strip is gone")
        assertFalse(html.contains("id=\"submitHint\""), "the keyboard hint beside the arrow is gone")
    }

    @Test
    @DisplayName("the live view can hide the step purpose and the tool rows independently")
    fun consolePageExposesTheStepViewSwitches() {
        listOf("intentToggle", "toolToggle").forEach { id ->
            assertTrue(html.contains("id=\"$id\""), "missing live-view switch #$id")
        }
        // A hidden family of rows stays rendered and is hidden by one class on the log, so
        // turning the switch back on shows the following steps at once.
        assertTrue(
            html.contains(".steps.hide-intent .step-intent"),
            "the intent rows need their own switch"
        )
        assertTrue(
            html.contains(".steps.hide-toolcalls .step-tool"),
            "the tool rows need their own switch"
        )
        assertTrue(html.contains("model.intent"), "the page must render the model.intent steps")
        // The intent switch also reaches the backend: the line exists only because the system
        // prompt asks for it, so hiding it must stop the request (and its token cost).
        assertTrue(html.contains("&intent=false"), "hiding the intent line must reach the backend")
        assertTrue(html.contains("b4.agent.web.intent"), "the switch is remembered across visits")
        // The view switches live in the settings dialog now: the run panel is only about
        // watching the run, so its header must not grow a control bar again.
        val runHead = html.substringAfter("id=\"runPanel\"").substringBefore("id=\"runBody\"")
        val settings = html.substringAfter("id=\"settingsDialog\"").substringBefore("</dialog>")
        listOf("intentToggle", "toolToggle", "verboseToggle", "autoScroll").forEach { id ->
            assertTrue(settings.contains("id=\"$id\""), "the view switch #$id belongs to the settings dialog")
            assertFalse(runHead.contains("id=\"$id\""), "the run panel must not keep the switch #$id")
        }
    }

    @Test
    @DisplayName("the one composer button submits or stops, and a bare Enter never sends")
    fun consolePageUsesOneButtonForSubmitAndStop() {
        assertTrue(html.contains("function syncSubmitButton("), "one place decides the button's state")
        assertTrue(
            html.contains("btn.textContent = stop ? '■' : '↑'"),
            "the button is an up arrow, and the stop mark while a task runs",
        )
        assertTrue(
            html.contains("void cancelTask(); return;"),
            "clicking the stop mark must stop the running task",
        )
        // A bare Enter stays a newline; the task is submitted by click or a modified Enter.
        assertTrue(
            html.contains("if (!event.ctrlKey && !event.metaKey && !event.shiftKey) return;"),
            "Ctrl/⌘/Shift+Enter submit, a bare Enter does not",
        )
    }

    @Test
    @DisplayName("the run body is minimal by default so the result owns the main area")
    fun consolePageDefaultsToMinimalRunView() {
        // The durable preference lives on state so init can respect it and toggling survives
        // across tasks. The body class is what actually hides the run body.
        assertTrue(html.contains("runMinimal: true"), "minimal is the default")
        assertTrue(html.contains("function setRunMinimal("), "one helper owns the state + body class")
        assertTrue(html.contains("document.body.classList.toggle('run-minimal', next)"))
        // The run panel no longer flexes its way to match the result — both sections are in
        // a column but the run asks for auto height, so the result gets the stretch.
        assertTrue(html.contains(".run {") && html.contains("flex: 0 0 auto"), "run asks for no extra height")
        assertTrue(html.contains(".run-body {") && html.contains("max-height: 260px; overflow: auto"),
            "when opened, the run body is bounded so the result remains the primary column")
        // The only entry point to peek at the process is the run panel header itself; the
        // result hero no longer carries a toggle button (it was removed for visual clarity).
        assertTrue(html.contains("id=\"runToggle\""), "the run panel header toggles minimal on click")
    }

    @Test
    @DisplayName("the sidebar defaults to collapsed — the operator resumes a session by choice")
    fun consolePageDefaultsToCollapsedSidebar() {
        assertTrue(
            html.contains("state.sidebarCollapsed = prefs.collapsed === undefined ? true : !!prefs.collapsed"),
            "first visit lands with the sidebar out of the way",
        )
        // Opening it once writes the preference and we honour whatever the user last picked.
        assertTrue(html.contains("function applySidebarLayout("), "one helper reads the state into the body class")
        assertTrue(html.contains("document.body.classList.toggle('sidebar-collapsed', !!state.sidebarCollapsed)"))
    }

    @Test
    @DisplayName("the docked composer floats bottom-right and can be shrunk")
    fun consolePageFloatsComposerBottomRight() {
        // The dock no longer spans the full bottom — it's a fixed pill in the bottom-right
        // corner so the result panel reads down to the viewport.
        assertTrue(html.contains("body.composer-docked .composer-wrap"), "docked is still the trigger class")
        assertTrue(html.contains("right: 24px"), "floated from the right")
        assertTrue(html.contains("bottom: 24px"), "floated from the bottom")
        assertTrue(html.contains("width: 500px"), "bounded width")
        // The shrink toggle is wired up and persists.
        assertTrue(html.contains("id=\"minComposerBtn\""), "dock carries its own shrink button")
        assertTrue(html.contains("function setComposerMinimized("), "one helper owns the shrink state")
        assertTrue(html.contains("STORE_COMPOSER_MIN"), "the shrink choice is remembered")
        // Idle (centered) state is untouched — only the docked float responds to composer-minimized.
        assertTrue(html.contains("body.composer-docked.composer-minimized"), "minimized state only takes effect docked")
    }

    @Test
    @DisplayName("the top bar tightens once a task runs — the result owns the page")
    fun consolePageSlimsHeaderWhenDocked() {
        // Idle keeps a relaxed header (brand title visible, 16px bottom margin). Once docked,
        // we collapse it to a tight pill so the breathing room goes to the result card.
        assertTrue(html.contains("body.composer-docked header.top { margin-bottom: 4px; gap: 8px; }"))
        assertTrue(html.contains("body.composer-docked header.top h1 { display: none; }"))
        assertTrue(html.contains("body.composer-docked .top-links { display: none; }"))
    }

    @Test
    @DisplayName("the result card is a flat container — evidence sections separate by thin dividers")
    fun consolePageUsesFlatResultLayout() {
        // The hero (title + task line + buttons) is still the first visual anchor; below it
        // evidence sections no longer nest inside their own cards — they stack as flat segments
        // separated only by a top border.
        assertTrue(html.contains(".result {") && html.contains("padding: 0; border: 0; background: transparent"),
            "the result container is no longer a card")
        assertTrue(html.contains(".result-section {") && html.contains("border-top: 1px solid var(--border-soft)"),
            "each evidence section is separated from the one above by a thin line")
        // The answer (the one text the task was for) is visually distinct — green top border.
        assertTrue(html.contains(".result-section.answer-section") && html.contains("border-top: 2px solid var(--green)"),
            "the answer section keeps its visual weight via a green top divider")
    }

    @Test
    @DisplayName("the live view reads intent-first: tool calls are folded by default, one group at a time")
    fun consolePageFoldsToolCallsUnderTheIntent() {
        // The default view is the model's stated intents. Tool rows come back either all
        // at once (the switch) or one intent at a time (the card's fold) — never dropped.
        assertTrue(
            html.contains("<input type=\"checkbox\" id=\"toolToggle\">"),
            "the tool-call switch must be off unless the operator asks for it",
        )
        assertTrue(html.contains("readStore(STORE_TOOLCALLS) === 'on'"), "only a remembered choice turns it on")
        assertTrue(
            html.contains(".steps.hide-toolcalls .step-tool.group-open"),
            "one intent's tool calls must be unfoldable while the rest stay folded",
        )
        listOf("openGroup", "closeCurrentGroup", "attachToGroup", "setGroupOpen").forEach { name ->
            assertTrue(html.contains("function $name("), "missing fold helper $name")
        }
        // Tool calls with no intent above them still need a fold of their own.
        assertTrue(html.contains("openPlainGroup("), "orphan tool calls fold under a plain head")
        assertTrue(html.contains(".step-group"), "…and that head is styled as one")
    }

    @Test
    @DisplayName("the task panel is named by the model's title, with the instruction until it arrives")
    fun consolePageShowsTheModelWrittenTitle() {
        assertTrue(html.contains("'task.titled'"), "the title arrives as its own step on the stream")
        assertTrue(html.contains("setTaskTitle(ev.text)"), "…and is rendered into the heading")
        assertTrue(html.contains("id=\"runTitle\""), "the task panel needs a heading to name")
        assertTrue(html.contains("status.title"), "the status envelope names a task attached after the step")
        assertTrue(html.contains("showPendingTitle("), "the instruction stands in until the title exists")
        assertTrue(html.contains("task.title || task.instruction"), "a session's task rows are named the same way")
    }

    @Test
    @DisplayName("the result leads with the outcome, the task's title and one answer")
    fun consolePageLeadsWithOutcomeAndAnswer() {
        listOf("resultIcon", "resultBadge", "resultTitle", "resultTaskLine").forEach { id ->
            assertTrue(html.contains("id=\"$id\""), "missing result heading part #$id")
        }
        assertTrue(html.contains("renderResultHeading("), "the heading is rendered as one unit")
        assertTrue(html.contains("is-failed"), "the card wears the outcome")
        assertTrue(html.contains("answer-section"), "the answer is the primary block of the result")
        assertFalse(html.contains("final-answer-fold"), "the answer is no longer a fold beside a second summary")
    }

    @Test
    @DisplayName("every helper the submit path calls is declared at script scope")
    fun consolePageDeclaresTheSubmitHelpersInScriptScope() {
        // `submitTask` runs from a click and from the keyboard, so a helper declared inside
        // another function is `undefined` there. Submitting used to fail with
        // "parseModelPick is not defined" for exactly that reason while the rest of the page worked.
        val keywords = setOf("if", "for", "while", "switch", "catch", "return", "throw", "new", "function", "async")
        val browserGlobals = setOf(
            "String", "Number", "Object", "Array", "Error", "Promise", "Date", "JSON", "Math",
            "fetch", "setTimeout", "clearTimeout", "encodeURIComponent", "parseInt", "RegExp", "URLSearchParams",
        )
        val calls = Regex("""(?<![\w$.])([A-Za-z_$][\w$]*)\s*\(""")
        // Whole-line comments are dropped first: prose such as "… will appear (…)" reads as a call.
        val submitPath = (scriptScopeFunction("submitTask") + "\n" + scriptScopeFunction("startTask"))
            .replace(Regex("""(?m)^[ \t]*//.*$"""), "")

        val called = calls.findAll(submitPath)
            .map { it.groupValues[1] }
            .filter { it !in keywords && it !in browserGlobals }
            .toSortedSet()
        assertTrue("parseModelPick" in called, "the submit path is expected to read the model pick")

        called.forEach { name ->
            assertTrue(
                Regex("""(?m)^  (?:(?:async )?function|class|const|let|var) ${Regex.escape(name)}(?![\w$])""").containsMatchIn(html),
                "$name is called while submitting but not declared at script scope",
            )
        }
    }

    /** The declaration line and body of a script-scope function: up to the next script-scope line. */
    private fun scriptScopeFunction(name: String): String {
        val lines = html.lines()
        val start = lines.indexOfFirst {
            Regex("""^  (?:async )?function ${Regex.escape(name)}\(""").containsMatchIn(it)
        }
        assertTrue(start >= 0, "$name must be declared at script scope (two-space indent)")
        var end = start + 1
        while (end < lines.size && (lines[end].isBlank() || lines[end].startsWith("    "))) end++
        return lines.subList(start, end).joinToString("\n")
    }

    @Test
    @DisplayName("the console page has one composer: no separate steer box, no fixed tutorial steps")
    fun consolePageHasASingleComposer() {
        assertFalse(html.contains("id=\"steerInput\""), "steering must reuse the one composer input")
        assertFalse(html.contains("id=\"steerBox\""), "there must be no second input box")
        assertFalse(html.contains("第 1 步"), "fixed onboarding steps were replaced by the rotating tips")
        assertFalse(html.contains("遇到问题"), "the side help panel is gone")
    }

    @Test
    @DisplayName("the sidebar exposes workspaces, their sessions, and both collapse switches")
    fun consolePageHasTheSessionSidebar() {
        listOf(
            "sidebar",           // the panel itself
            "sessionTree",       // workspace -> session tree
            "sidebarToggle",     // collapse / expand the whole panel
            "sidebarCollapse",   // the in-panel variant of the same action
            "sidebarRefresh",    // re-read the tree
            "sidebarNewSession", // start a new session from the sidebar
            "sidebarEmpty",      // the empty state
        ).forEach { id ->
            assertTrue(html.contains("id=\"$id\""), "missing sidebar control #$id")
        }
        // The panel is fed by the session index endpoints, not by re-deriving tasks client-side.
        assertTrue(html.contains("/api/agent/sessions"), "the sidebar no longer calls the session index")
        assertTrue(html.contains("/context"), "a clicked session restores its context")
        // The two labels an operator must not have to guess.
        assertTrue(html.contains("工作区"), "the sidebar names the workspace grouping")
        assertTrue(html.contains("临时工作区"), "a session without --workspace is a temporary workspace")
        // A row is named by the task the session ran (the model's title, the instruction as
        // fallback), never by the opaque session id alone.
        assertTrue(
            html.contains("function sessionTaskLabel("),
            "the sidebar needs a friendly name for a session",
        )
        assertTrue(
            html.contains("task.title || task.instruction"),
            "the row keeps the model's title with the instruction as fallback",
        )
    }

    @Test
    @DisplayName("the page is a left-right shell: fixed session column, composer in the content column")
    fun consolePageUsesALeftRightShell() {
        // The sidebar is a body-level column (before the content) and the layout collapses by
        // one class on <body>; both are what make the two columns independent.
        val body = html.substringAfter("<body>")
        assertTrue(
            body.indexOf("id=\"sidebar\"") in 0 until body.indexOf("class=\"wrap\""),
            "the sidebar must be a body-level sibling of the content column, not nested in it",
        )
        assertTrue(html.contains("--sidebar-w"), "the content column still offsets by the sidebar width")
        assertTrue(html.contains("body.sidebar-collapsed"), "one class collapses the whole layout")
        // The docked composer is now a floating bottom-right pill, not a full-width bar tied
        // to the content column's left edge. Its DOM still lives in <main> (see below), so
        // it logically belongs to the content — just visually detached.
        assertTrue(html.contains("body.composer-docked .composer-wrap"), "the dock state still has its own body-triggered layout rule")
        assertTrue(html.contains("right: 24px") && html.contains("bottom: 24px"), "the dock anchors bottom-right as a pill, not as a full-width strip")
        // The composer lives inside <main> so the idle mode can center it with the headline.
        val main = html.indexOf("<main class=\"main\">")
        assertTrue(main in 0 until html.indexOf("id=\"composerWrap\""), "the composer must be inside the main column")
        assertTrue(html.indexOf("id=\"composerWrap\"") < html.indexOf("</main>"), "the composer stays in <main>")
    }

    @Test
    @DisplayName("the composer is centered while idle and docks to the bottom once a task runs")
    fun consolePageCentersThenDocksTheComposer() {
        assertTrue(html.contains("id=\"idleHero\""), "the idle page needs its headline above the composer")
        assertTrue(html.contains("composer-docked"), "one body class switches the composer mode")
        assertTrue(
            html.contains("body:not(.composer-docked) .main"),
            "idle centering is expressed in CSS, not by moving nodes",
        )
        assertTrue(
            html.contains("body.composer-docked .composer-wrap"),
            "the docked position is the override of the idle shape",
        )
        // The mode is driven by the two moments that matter: a started task and a restored session.
        assertTrue(html.contains("setComposerDocked(true)"), "starting a task must dock the composer")
        assertTrue(html.contains("setComposerDocked(false)"), "a brand-new session returns to the idle shape")
    }

    @Test
    @DisplayName("the composer's dialog picks the workspace the next tasks run in")
    fun consolePageHasTheWorkspacePicker() {
        listOf(
            "workspaceSelect",       // the dropdown in the composer's control row
            "refreshWorkspacesBtn",  // re-read the workspace list
            "composerSession",       // names the session the next task joins
        ).forEach { id ->
            assertTrue(html.contains("id=\"$id\""), "missing workspace control #$id")
        }
        assertTrue(
            html.indexOf("id=\"composerWrap\"") < html.indexOf("id=\"workspaceSelect\""),
            "the workspace picker belongs to the composer, not to the settings dialog",
        )
        assertTrue(html.contains("b4.agent.web.workspace"), "the choice is remembered across visits")
        assertTrue(html.contains("&workspace="), "the submission carries the chosen workspace")
    }

    @Test
    @DisplayName("the sidebar remembers its own layout without a server round-trip")
    fun consolePagePersistsSidebarState() {
        assertTrue(html.contains("b4.agent.web.sidebar"), "sidebar prefs need their own storage key")
        assertTrue(html.contains("sidebarGroups"), "folded workspaces are remembered per group")
        assertTrue(html.contains("localStorage"), "layout prefs are client-side")
    }

    @Test
    @DisplayName("both palettes are token blocks and no rule below them names a colour")
    fun consolePageDeclaresBothPalettesAsTokens() {
        assertTrue(
            html.contains(":root[data-theme=\"light\"]"),
            "the light palette must be a second token block, not a second stylesheet",
        )
        // Everything after the light block is rules. A hex/rgba literal there would stay dark
        // (or stay light) no matter what the attribute says, so the theme would rot silently.
        val style = html.substringAfter("<style>").substringBefore("</style>")
        val rules = style.substringAfter(":root[data-theme=\"light\"]").substringAfter("}")
        assertFalse(Regex("""#[0-9a-fA-F]{3,8}\b""").containsMatchIn(rules), "raw hex outside the token blocks")
        assertFalse(Regex("""rgba?\(""").containsMatchIn(rules), "raw rgba outside the token blocks")
        assertTrue(html.contains("color-scheme"), "native controls and scrollbars follow the palette")
        assertTrue(html.contains("data-theme"), "the resolved theme drives the light block")
    }

    @Test
    @DisplayName("the appearance switch follows the system by default and is remembered")
    fun consolePageOffersTheAppearanceSwitch() {
        assertTrue(html.contains("id=\"themeSelect\""), "the settings dialog needs the appearance control")
        listOf("auto", "light", "dark").forEach { choice ->
            assertTrue(html.contains("value=\"$choice\""), "missing appearance choice $choice")
        }
        assertTrue(html.contains("b4.agent.web.theme"), "the choice is remembered across visits")
        assertTrue(html.contains("prefers-color-scheme: dark"), "auto has to resolve against the system")
        assertTrue(html.contains("applyThemeChoice("), "the attribute is applied from one place")
    }

    @Test
    @DisplayName("the model pickers offer only the current generation of each provider")
    fun consolePageListsOnlyCurrentModels() {
        // The curated list follows the cc-switch model catalog: the first entry of each group
        // is providers.json's defaultModel, and retired generations are gone so the dropdown
        // never offers a model the vendor has stopped selling.
        listOf(
            "deepseek-flash", "openai/gpt-6.1-sol", "gpt-6.1-sol", "claude-sonnet-5.5",
            "kimi-k3.1-pro", "doubao-seed-2-1-pro-260915", "qwen3.8-max", "glm-5.3",
            "gemini-3.8-flash", "mistral-large-4", "grok-4.5", "openai/gpt-oss-120b",
        ).forEach { model ->
            assertTrue(html.contains("'$model'"), "current model $model is missing from the picker")
        }
        listOf(
            "deepseek-reasoner", "gpt-4o.5", "claude-sonnet-4-6", "kimi-k2.6",
            "glm-4.7", "gemini-3.0-flash", "mistral-large-latest", "llama-3.3-70b",
        ).forEach { legacy ->
            assertFalse(html.contains("'$legacy"), "retired model $legacy must be dropped from the picker")
        }
    }

    @Test
    @DisplayName("the settings dialog offers the same model and reasoning picks as the composer")
    fun consolePageExposesTheModelPicksInSettings() {
        // The composer hides its LLM pickers while a task runs, so the settings dialog has to
        // carry the same pair. Both mirrors write the same storage keys through one helper,
        // which is what keeps the two selects from disagreeing.
        val settings = html.substringAfter("id=\"settingsDialog\"").substringBefore("</dialog>")
        listOf("settingsModelSelect", "settingsEffortSelect", "settingsLlmReset").forEach { id ->
            assertTrue(settings.contains("id=\"$id\""), "missing model control #$id in the settings dialog")
        }
        assertTrue(html.contains("id=\"modelSelect\""), "the composer keeps its own model picker")
        assertTrue(html.contains("id=\"effortSelect\""), "the composer keeps its own reasoning picker")
        assertTrue(html.contains("function applyModelPick("), "one helper keeps both model mirrors in step")
        assertTrue(html.contains("function applyEffortPick("), "one helper keeps both reasoning mirrors in step")
        assertTrue(html.contains("EFFORT_OPTIONS"), "both reasoning pickers read one option list")
    }
}
