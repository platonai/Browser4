package ai.platon.pulsar.coding

import ai.platon.pulsar.coding.sandbox.ExecutionSandbox
import ai.platon.pulsar.coding.sandbox.ExecutionSandboxes
import ai.platon.pulsar.coding.sandbox.SandboxFileOps
import ai.platon.pulsar.coding.sandbox.SandboxedFileOps
import org.slf4j.LoggerFactory
import java.nio.file.Path

/**
 * Single construction point for the coding components consumed by every agent entry path.
 *
 * Before this factory existed, `AgentToolManager`, `CodingToolExecutor` and `MCPToolController`
 * each hand-built a [CodingAgentShell] and a [CodingAgentFileSystem] from the same JVM properties,
 * so a new switch had to be wired in three places and could silently drift. New options are added
 * here only.
 *
 * The factory maps the policy fields onto the component constructors; it does **not** enforce the
 * preset. Preset enforcement lives in [AgentAccessPolicy.allowsTool] and in the tool executor, so
 * that a component created for an internal purpose (for example the build runner) cannot become a
 * bypass. The component-level flags ([CodingAgentShell.allowExecution], [CodingAgentFileSystem.readOnly])
 * are projections of the preset, not its definition: they make the *component* refuse, so a direct
 * holder of a shell or file-system instance cannot re-open what the tool gate closed.
 */
object CodingComponents {

    private val logger = LoggerFactory.getLogger(CodingComponents::class.java)

    init {
        // Plan P3-1: an unknown `browser4.agent.sandbox` id must stop the start, not the first
        // command. This object is the coding domain's construction point, so it fails here.
        ExecutionSandboxes.validateConfigured()
        warnDeprecatedStringSwitches()
    }

    /**
     * Plan P3-5 (D2): the shell's string checks are advisory, and both legacy switches are
     * deprecated. Tell the operator once, at the domain's single construction point, so a
     * deployment that still sets them knows the OS sandbox — not these switches — is the boundary.
     */
    private fun warnDeprecatedStringSwitches() {
        if (System.getProperty("browser4.agent.shell.pathGuard", "on").lowercase() == "off") {
            logger.warn(
                "{} is deprecated and advisory only: it relaxes a fast-fail check, not the boundary; " +
                    "enforcement comes from the OS sandbox (browser4.agent.sandbox)",
                "browser4.agent.shell.pathGuard=off",
            )
        }
        if (System.getProperty(AgentAccessPolicy.PROP_ALLOW_EXTERNAL_ACCESS, "false").toBoolean()) {
            logger.warn(
                "{} is deprecated and advisory only: prefer browser4.agent.access; {}",
                "browser4.agent.allowExternalAccess=true",
                // Deliberately neutral: this runs at domain construction, before any task exists, so
                // there is no per-task backend to name — and the bare property reads `off` even when
                // a mode chain will select `windows-low-il` (run 4125acaa, 2026-11-19). The tool
                // refusals name the resolved backend; `coding.permissions` reports it per task.
                "see coding.permissions for the layer actually in force",
            )
        }
    }

    /** Boundary grant used by [CodingAgentFileSystem] (canonical scope). */
    val CAP_FS_BOUNDARY: CapabilityId = CapabilityId("cap-fs-boundary")

    /** Boundary grant used by [CodingAgentShell] (lexical scope + toolchain/launcher exemptions). */
    val CAP_SHELL_BOUNDARY: CapabilityId = CapabilityId("cap-shell-boundary")

    /**
     * Boundary authorizers cached by canonical workspace root **and** the readable roots in effect,
     * so the file system and the shell built for the same workspace share one instance (A5: single
     * construction point, no drift).
     *
     * The scope depends on the workspace and on [ReadablePaths] (an operator-set `browser4.agent.readPaths`
     * changes it at runtime, and tests flip it), so both are in the key. The cache is bounded: every
     * task gets a fresh `baseDir/workspace.<taskId>`, so without a bound it would grow for the life
     * of the backend. The [LinkedHashMap] is access-ordered, so the least recently used workspace is
     * evicted once [MAX_BOUNDARY_AUTHORIZERS] is reached.
     */
    internal const val MAX_BOUNDARY_AUTHORIZERS = 64

    private val boundaryAuthorizerLock = Any()

    /** Cache key: the canonical workspace root plus the readable roots it was built with. */
    private data class BoundaryKey(
        val root: Path,
        val readableRoots: List<Path>,
        /** Folders `agent run --add-dir` granted to the task, normalized and sorted. */
        val additionalDirs: List<Path>,
        /** Other tasks' workspaces in scope ([TaskWorkspaces]), normalized and sorted. */
        val taskWorkspaces: List<Path> = emptyList(),
    )

    private val boundaryAuthorizers = object : LinkedHashMap<BoundaryKey, Authorizer>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<BoundaryKey, Authorizer>?): Boolean =
            size > MAX_BOUNDARY_AUTHORIZERS
    }

    /** Number of cached boundary authorizers; exposed for tests that pin the bound. */
    internal fun cachedBoundaryAuthorizerCount(): Int = synchronized(boundaryAuthorizerLock) {
        boundaryAuthorizers.size
    }

    /**
     * Effects every boundary entry is in scope for. Both boundary grants allow read and write; a
     * read-only root would be a separate entry, so this stays one set rather than a per-entry field.
     */
    private val BOUNDARY_EFFECTS = setOf(Effect.FS_READ, Effect.FS_WRITE)

    /**
     * JDK, package caches, temp and the OS directory — what a build legitimately reaches outside
     * the workspace, as named scope entries. The single source of truth for [toolchainRoots] and
     * for [scopeManifest]; the ids are the keys P0-1 observation data is recorded under.
     */
    internal fun toolchainEntries(): List<ScopeEntry> {
        val home = runCatching { Path.of(System.getProperty("user.home")) }.getOrNull()
        val shellGrant = setOf(CAP_SHELL_BOUNDARY)
        fun entry(id: String, path: Path) =
            ScopeEntry("toolchain:$id", path.toAbsolutePath().normalize(), ScopeKind.TOOLCHAIN, BOUNDARY_EFFECTS, shellGrant)
        return listOfNotNull(
            runCatching { Path.of(System.getProperty("java.home")) }.getOrNull()?.let { entry("jdk", it) },
            // `$JAVA_HOME` / `%JAVA_HOME%` may name a different JDK than the one running the backend
            // (Maven toolchains, a launcher script); the exception exists for *the JDK*, not for one
            // particular installation. Backslashes are normalised so a Windows spelling resolves on
            // POSIX too.
            System.getenv("JAVA_HOME")?.takeIf { it.isNotBlank() }?.replace('\\', '/')
                ?.let { runCatching { Path.of(it) }.getOrNull() }?.let { entry("jdk-declared", it) },
            home?.resolve(".m2")?.let { entry("maven", it) },
            home?.resolve(".gradle")?.let { entry("gradle", it) },
            home?.resolve(".cache")?.let { entry("cache", it) },
            // JVM build daemons keep their client markers and run files here, not in ~/.m2: a
            // confined child could not write `%LOCALAPPDATA%\kotlin\daemon\kotlin-daemon-client-*.tmp`,
            // so kapt aborted with AccessDeniedException and `coding.verify` failed on a
            // source-clean module (2026-11-20 agent run). A cache, like ~/.m2 — granted writable.
            System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                ?.let { runCatching { Path.of(it) }.getOrNull() }
                ?.resolve("kotlin")?.let { entry("kotlin-local", it) },
            home?.resolve(".kotlin")?.let { entry("kotlin-home", it) },
            runCatching { Path.of(System.getProperty("java.io.tmpdir")) }.getOrNull()?.let { entry("tmp", it) },
            runCatching { Path.of(System.getenv("SystemRoot") ?: "C:/Windows") }.getOrNull()?.let { entry("os-root", it) },
        )
    }

    /**
     * JDK, package caches, temp and the OS directory — what a build legitimately reaches outside
     * the workspace. Shared so the boundary [Authorizer] and the shell agree on the B4 roots.
     */
    internal fun toolchainRoots(): List<Path> = toolchainEntries().map { it.path }

    /**
     * Toolchain roots the Windows sandbox must be granted explicitly (plan P1-3).
     *
     * Only the entries that live in the operator's profile need a grant: a low-privilege account
     * cannot read them otherwise. The OS directory is already readable by `Users`, and the backend
     * temp directory is private data the child does not need — its own temp comes from the logon
     * token environment — so neither is granted.
     */
    internal fun sandboxReadOnlyRoots(): List<Path> =
        toolchainEntries()
            .filter { it.id != "toolchain:os-root" && it.id != "toolchain:tmp" }
            .map { it.path }

    /**
     * The effective boundary scope for [root] as named entries (plan P0-2).
     *
     * The workspace and its mirrored module roots are in both grants (the file system canonicalises
     * and the shell judges spelling), as is the checkout those mirrors come from
     * ([ScopeKind.SOURCE] — the code a self-development task edits); toolchain roots are
     * shell-only, which is why the two grants have different scopes at all; the readable roots
     * ([ReadablePaths]) are in both grants for **reads only**. This is the list observation data
     * attaches to and the list [ScopeNarrowing] advises on — it is derived, not yet declared, so
     * P0-1 output can turn the toolchain entries into explicit declared roots without moving
     * anything else.
     *
     * @param root the workspace root
     * @param readableRoots the readable roots in effect; defaults to [ReadablePaths.roots]
     * @param additionalDirs folders granted to the task besides the workspace
     *   (`agent run --add-dir`); they are read+write in both boundary grants
     * @param taskWorkspaces other tasks' workspaces in scope
     *   ([AgentAccessPolicy.allowTaskWorkspaceWrites]); read+write in both grants when the policy
     *   allows it, and never an ancestor of a workspace (`workspace.archive`, `agent/skills`)
     */
    internal fun scopeManifest(
        root: Path,
        readableRoots: List<Path> = ReadablePaths.roots(),
        additionalDirs: Collection<Path> = emptyList(),
        taskWorkspaces: Collection<Path> = emptyList(),
    ): List<ScopeEntry> {
        val realRoot = runCatching { root.toRealPath() }.getOrDefault(root.toAbsolutePath().normalize())
        val boundaryGrants = setOf(CAP_FS_BOUNDARY, CAP_SHELL_BOUNDARY)
        val workspace = ScopeEntry("workspace", realRoot, ScopeKind.WORKSPACE, BOUNDARY_EFFECTS, boundaryGrants)
        val mirrors = MirrorRoots.derive(realRoot).sortedBy { it.toString() }.map {
            ScopeEntry("mirror:$it", it, ScopeKind.MIRROR, BOUNDARY_EFFECTS, boundaryGrants)
        }
        // The checkout the mirror is built from: the code this task develops. Read+write in both
        // grants, because a self-development task edits the repository it runs from and the mirror
        // only links the reactor modules — `.git`, `bin/`, `cli/`, `docs/` and the absolute spelling
        // of a module path exist there only. Null for a workspace that mirrors nothing.
        val source = MirrorRoots.sourceRoot(realRoot)
            ?.let { ScopeEntry("source:$it", it, ScopeKind.SOURCE, BOUNDARY_EFFECTS, boundaryGrants) }
        val toolchain = toolchainEntries()
        // A readable root that is already an exact workspace/mirror/source/toolchain entry adds
        // nothing; the entry would only duplicate the id space. Ancestors are kept: the data root
        // that contains the workspace grants reads *beyond* it, which is the whole point.
        val known = (listOf(workspace) + mirrors + listOfNotNull(source) + toolchain)
            .map { runCatching { it.path.toRealPath() }.getOrDefault(it.path) }
            .toSet()
        val readable = readableRoots
            .map { runCatching { it.toRealPath() }.getOrDefault(it.toAbsolutePath().normalize()) }
            .distinct()
            .filterNot { it in known }
            .sortedBy { it.toString() }
            .map {
                ScopeEntry(
                    id = "readable:$it",
                    path = it,
                    kind = ScopeKind.READABLE,
                    effects = setOf(Effect.FS_READ),
                    grants = boundaryGrants,
                )
            }
        // Folders `agent run --add-dir` granted. Read+write like the workspace (the preset still
        // decides whether anything may be written), so one entry covers "readable, writable and
        // executable" without a second switch. A folder that is already an exact boundary root is
        // dropped: the workspace entry already covers it.
        val added = additionalDirs
            .map { runCatching { it.toRealPath() }.getOrDefault(it.toAbsolutePath().normalize()) }
            .distinct()
            .filterNot { it in known }
            .sortedBy { it.toString() }
            .map {
                ScopeEntry(
                    id = "added:$it",
                    path = it,
                    kind = ScopeKind.ADDED,
                    effects = BOUNDARY_EFFECTS,
                    grants = boundaryGrants,
                )
            }
        return listOf(workspace) + mirrors + listOfNotNull(source) + toolchain + readable + added +
            taskWorkspaceEntries(taskWorkspaces, known, boundaryGrants)
    }

    /**
     * Other tasks' workspaces as scope entries ([ScopeKind.TASK_WORKSPACE]).
     *
     * Split out so the derivation is testable on its own and so [scopeManifest] stays a list of
     * entries rather than a list of special cases. A candidate is dropped when it is already an
     * exact boundary root ([known]) — the workspace/mirror entry covers it then.
     */
    internal fun taskWorkspaceEntries(
        taskWorkspaces: Collection<Path>,
        known: Set<Path>,
        grants: Set<CapabilityId>,
    ): List<ScopeEntry> = taskWorkspaces
        .map { runCatching { it.toRealPath() }.getOrDefault(it.toAbsolutePath().normalize()) }
        .distinct()
        .filterNot { it in known }
        .sortedBy { it.toString() }
        .map {
            ScopeEntry(
                id = "task-workspace:$it",
                path = it,
                kind = ScopeKind.TASK_WORKSPACE,
                effects = BOUNDARY_EFFECTS,
                grants = grants,
            )
        }

    /**
     * The single boundary [Authorizer] shared by the file system and the shell for a workspace.
     *
     * Holds two grants on the same instance:
     * - [CAP_FS_BOUNDARY]: canonical (real-path) scope over the workspace root and its mirrored
     *   module roots — what the file tools use, so a junction inside the workspace that points
     *   outside is refused.
     * - [CAP_SHELL_BOUNDARY]: lexical scope over the same roots plus the toolchain locations
     *   ([toolchainRoots]) and launcher basenames/extensions — what the shell uses, because its
     *   historical contract judges a path by how it is spelled and build launchers must stay
     *   usable wherever they live.
     *
     * Both scopes are read from [scopeManifest], so the manifest and the grants cannot drift apart.
     * The readable roots ([ReadablePaths]) are in the read scope of both grants and in neither write
     * scope: Browser4's own data and checkout folders are there to be read. Each caller pins its
     * grant via [Request.capabilityId], so the shell's wider scope cannot accidentally cover a
     * file-system request.
     *
     * @param root the workspace root
     * @param additionalDirs folders `agent run --add-dir` granted to this task; they join the
     *   read **and** write scope of both grants, so the file tools and the shell agree on them
     * @param taskWorkspaces other tasks' workspaces in scope
     *   ([taskWorkspaceRoots]); they join both grants the same way, so a run can write a
     *   deliverable into another task's workspace
     */
    fun boundaryAuthorizer(
        root: Path,
        additionalDirs: Collection<Path> = emptyList(),
        taskWorkspaces: Collection<Path> = emptyList(),
    ): Authorizer {
        val realRoot = runCatching { root.toRealPath() }.getOrDefault(root.toAbsolutePath().normalize())
        val extras = additionalDirs.map { it.toAbsolutePath().normalize() }.distinct().sortedBy { it.toString() }
        val task = taskWorkspaces.map { it.toAbsolutePath().normalize() }.distinct().sortedBy { it.toString() }
        val key = BoundaryKey(realRoot, ReadablePaths.roots(), extras, task)
        synchronized(boundaryAuthorizerLock) {
            boundaryAuthorizers[key]?.let { return it }
            val built = buildBoundaryAuthorizer(key)
            boundaryAuthorizers[key] = built
            return built
        }
    }

    private fun buildBoundaryAuthorizer(key: BoundaryKey): Authorizer {
        val manifest = scopeManifest(key.root, key.readableRoots, key.additionalDirs, key.taskWorkspaces)
        // The manifest is the single source of truth: an entry's `effects` say whether its path is
        // read-only (the readable roots) or read+write (workspace, mirrors, shell toolchain roots).
        fun rootsOf(grant: CapabilityId, effect: Effect): Set<Path> =
            manifest.filter { grant in it.grants && effect in it.effects }.map { it.path }.toSet()
        fun readRoots(grant: CapabilityId) = rootsOf(grant, Effect.FS_READ)
        fun writeRoots(grant: CapabilityId) = rootsOf(grant, Effect.FS_WRITE)
        return Authorizer(
            listOf(
                Capability(
                    id = CAP_FS_BOUNDARY,
                    effects = setOf(Effect.FS_READ, Effect.FS_WRITE),
                    scope = Scope(
                        readPaths = readRoots(CAP_FS_BOUNDARY),
                        writePaths = writeRoots(CAP_FS_BOUNDARY),
                    ),
                    source = CapabilitySource.PRESET,
                ),
                Capability(
                    id = CAP_SHELL_BOUNDARY,
                    effects = setOf(Effect.FS_READ, Effect.FS_WRITE),
                    scope = Scope(
                        readPaths = readRoots(CAP_SHELL_BOUNDARY),
                        writePaths = writeRoots(CAP_SHELL_BOUNDARY),
                        launcherBasenames = CodingAgentShell.LAUNCHER_BASENAMES,
                        executableExtensions = CodingAgentShell.EXECUTABLE_EXTENSIONS,
                        canonicalize = false,
                    ),
                    source = CapabilitySource.PRESET,
                ),
            ),
        )
    }

    /**
     * Builds a [CodingAgentShell] honouring the policy's shell-related switches.
     *
     * `allowExecution` is a projection of [AgentAccessPolicy.allowsExec]: under a preset that does not
     * grant execution, the model-facing shell refuses every command. The build entry points do not use
     * this instance — they use [buildShell] — so `read-build` can still run the project build.
     *
     * @param root the workspace root used as the shell base directory
     * @param policy the policy to read `allowExternalAccess` / `allowNetwork` / `allowDestructive` /
     *   `sensitivePaths` / `protectedDirs` from
     * @param sessionEnv variables seeded into every command (e.g. the backend URL and state
     *   namespace that keep a nested `browser4-cli` on the agent's backend and session)
     * @param productCliChannelVeto refusal for a literal `browser4-cli <args>` call, judged on
     *   the arguments after the program name; `null` disables the check. The agent passes the
     *   browser-channel gate here, because a shell call was the way around it.
     */
    fun shell(
        root: Path,
        policy: AgentAccessPolicy = AgentAccessPolicy.serverDefault,
        sessionEnv: Map<String, String> = emptyMap(),
        productCliChannelVeto: ((args: String) -> String?)? = null,
    ): CodingAgentShell {
        val taskWorkspaces = taskWorkspaceRoots(root, policy)
        val boundary = policy.boundaryOrUnrestricted(root, taskWorkspaces)
        return CodingAgentShell(
            baseDir = root,
            sandbox = sandbox(policy),
            unrestricted = policy.unrestricted,
            allowNetwork = policy.allowNetwork,
            allowNetworkProvider = { policy.allowNetwork || policy.hasActiveNetworkGrant() },
            allowDestructive = policy.allowDestructive,
            allowExternalAccess = policy.allowExternalAccess,
            allowExecution = policy.allowsExec(),
            allowExecutionProvider = { policy.allowsExec() },
            commandAllowedProvider = { policy.allowsCommandExecution(it) },
            productCliChannelVeto = productCliChannelVeto,
            sensitivePaths = policy.sensitivePaths,
            protectedDirs = policy.effectiveProtectedDirs(),
            boundaryAuthorizer = boundary,
            initialSessionEnv = sessionEnv,
            readableRoots = ReadablePaths.roots().toSet(),
            additionalDirs = policy.additionalDirs,
            taskWorkspaceRoots = taskWorkspaces.toSet(),
        )
    }

    /**
     * Builds the internal build shell — the one `coding.mvnBuild` / `verify` / `validate` /
     * `devTask` run through.
     *
     * A preset that forbids execution must still be able to run the project's own build, otherwise
     * `read-build` (whose whole point is "read + self-check") would have no way to build at all.
     * Two shells therefore exist per target: the model-facing one ([shell], used by `coding.shell*`)
     * and this one, which is only reachable through the build entry points.
     *
     * Under [AccessPreset.FULL] the model shell is returned unchanged: builds share its session
     * environment and command history exactly as before. Under a restricted preset a **separate**
     * instance is built in the [CodingAgentShell] build-only tier, so the build never inherits a
     * permissive command set.
     *
     * @param root the workspace root used as the shell base directory
     * @param policy the policy to read the shell switches from
     * @param modelShell the target's model-facing shell, reused under [AccessPreset.FULL]
     */
    fun buildShell(
        root: Path,
        policy: AgentAccessPolicy = AgentAccessPolicy.serverDefault,
        modelShell: CodingAgentShell? = null,
    ): CodingAgentShell {
        // Only the preset itself may reuse the model shell. An operator grant can make
        // `allowsExec()` true, but the model shell now carries a command-scope provider that
        // approves one program; reusing it would make a permitted build fail on `mvn` because a
        // grant for `git` does not cover it.
        if (policy.preset == AccessPreset.FULL) return modelShell ?: shell(root, policy)
        val taskWorkspaces = taskWorkspaceRoots(root, policy)
        val boundary = policy.boundaryOrUnrestricted(root, taskWorkspaces)
        return CodingAgentShell(
            baseDir = root,
            sandbox = sandbox(policy),
            unrestricted = policy.unrestricted,
            buildOnly = true,
            allowNetwork = policy.allowNetwork,
            allowNetworkProvider = { policy.allowNetwork || policy.hasActiveNetworkGrant() },
            allowDestructive = policy.allowDestructive,
            allowExternalAccess = policy.allowExternalAccess,
            sensitivePaths = policy.sensitivePaths,
            protectedDirs = policy.protectedDirs,
            boundaryAuthorizer = boundary,
            readableRoots = ReadablePaths.roots().toSet(),
            additionalDirs = policy.additionalDirs,
            taskWorkspaceRoots = taskWorkspaces.toSet(),
        )
    }

    /**
     * Builds a [CodingAgentFileSystem] honouring the policy's file-related switches.
     *
     * `readOnly` is a projection of [AgentAccessPolicy.allowsFileMutation]: `read` and `read-build`
     * get a file system whose mutators refuse, so a mutating call that reaches the file system does
     * not depend on the tool gate having run first.
     *
     * The readable roots ([ReadablePaths]) are passed explicitly as well as through the boundary
     * authorizer: the file system needs them for the credential relaxation (a readable root that is
     * also on the sensitive list) and for the read-only-root refusal message.
     *
     * @param root the workspace root
     * @param policy the policy to read `allowExternalAccess` / `allowDestructive` / `protectedFiles` from
     * @param persistSnapshots whether file snapshots survive a restart (the MCP path enables it)
     */
    fun fs(
        root: Path,
        policy: AgentAccessPolicy = AgentAccessPolicy.serverDefault,
        persistSnapshots: Boolean = false,
    ): CodingAgentFileSystem {
        val taskWorkspaces = taskWorkspaceRoots(root, policy)
        val boundary = policy.boundaryOrUnrestricted(root, taskWorkspaces)
        return CodingAgentFileSystem(
            workspaceRoot = root,
            allowExternalAccess = policy.allowExternalAccess,
            allowDestructive = policy.allowDestructive,
            readOnly = !policy.allowsFileMutation(),
            readOnlyProvider = { !policy.allowsFileMutation() },
            writeAllowedProvider = { policy.allowsMutationOf(it) },
            protectedFiles = policy.effectiveProtectedFiles(),
            protectedDirs = policy.effectiveProtectedDirs(),
            sensitivePaths = policy.sensitivePaths,
            persistSnapshots = persistSnapshots,
            boundaryAuthorizer = boundary,
            readableRoots = ReadablePaths.roots().toSet(),
            additionalDirs = policy.additionalDirs,
            taskWorkspaceRoots = taskWorkspaces.toSet(),
            // Plan P3-6: the write side of the same boundary the shell gets. Provider, not instance:
            // the backend follows the task's mode, and an installation without a usable backend
            // silently keeping the in-process path is exactly the drift this seam must not have —
            // so the provider answers `null` only for a backend that *cannot* execute file ops.
            mutationOpsProvider = { fileOps(policy, root, taskWorkspaces) },
            // The refusals must name the layer this task actually runs under, not the bare
            // `browser4.agent.sandbox` property (which reads `off` while the coding chain runs
            // windows-low-il — run 4125acaa, 2026-11-19). Lazy: resolving instantiates/probes the
            // backend, and a refusal is rare compared with a tool call.
            sandboxIdProvider = { sandbox(policy).id },
        )
    }

    /**
     * The write-side OS boundary for [policy] in [root], or `null` when this task has none.
     *
     * `null` means the historical in-process write path and only two things produce it: an
     * `--unrestricted` task (which asks for the operator's own permissions) and a backend that
     * cannot execute file operations inside its boundary ([ExecutionSandbox.executesFileOps]).
     * `coding.permissions` reports which of the two applies, because "no boundary" and "boundary that
     * does not cover this channel" are different facts.
     *
     * A backend that *can* but fails to start is not `null`: [SandboxFileOps] throws and the tool call
     * is refused. Falling back to an unconfined write there would silently undo the whole point.
     *
     * @param policy the task's policy
     * @param root the task's workspace
     * @param taskWorkspaces other tasks' workspaces in scope; the caller passes the list it already
     *   resolved, because this runs on **every** mutation and the derivation is a directory scan
     */
    fun fileOps(
        policy: AgentAccessPolicy,
        root: Path,
        taskWorkspaces: Collection<Path> = taskWorkspaceRoots(root, policy),
    ): SandboxFileOps? {
        if (policy.unrestricted) return null
        val sandbox = sandbox(policy)
        // The sandboxed writer needs every root the string layer allows, otherwise a write into
        // another task's workspace is accepted by the boundary and refused by the OS. Other tasks'
        // workspaces go in as their day directories ([TaskWorkspaces.sandboxRoots]): one label/ACE
        // per day instead of one per task, and it covers a task that starts after this one.
        val extraRoots = policy.additionalDirs.toList() + TaskWorkspaces.sandboxRoots(taskWorkspaces)
        return SandboxedFileOps.forSandbox(sandbox, root, extraRoots.distinct())
    }

    /**
     * The boundary a `b4.run` (`browser4-cli`) launch must use, or `null` to keep it in the backend.
     *
     * `b4.run` is a *product* channel: the CLI is installed under the operator profile and talks to
     * this backend over `127.0.0.1`. A backend that cannot host that (the AppContainer: profile
     * unreachable, loopback refused — measured 2026-11-17) would make `b4.run` fail outright, so the
     * channel keeps the historical launch and `coding.permissions` names it as outside the boundary.
     * That is deliberately **not** a silent fallback: the resolve is a declared backend capability
     * ([ExecutionSandbox.executesProductCommands]) and the report follows it (design §14.2.1).
     */
    fun b4RunSandbox(policy: AgentAccessPolicy): ExecutionSandbox? =
        productCommandSandbox(policy, sandbox(policy))

    /**
     * The decision behind [b4RunSandbox], split out so it can be pinned without resolving a real
     * backend: unrestricted, and a backend that cannot host the CLI, both mean `null`.
     */
    internal fun productCommandSandbox(
        policy: AgentAccessPolicy,
        sandbox: ExecutionSandbox,
    ): ExecutionSandbox? = if (policy.unrestricted || !sandbox.executesProductCommands) null else sandbox

    /**
     * Other tasks' workspaces this policy puts in scope, newest first.
     *
     * Empty when the policy says no ([AgentAccessPolicy.allowTaskWorkspaceWrites]) — the single
     * gate for all three consumers: the boundary grants, the sandbox grants and the
     * `coding.permissions` report. The set is resolved from the *current* workspace: a sibling is
     * only in scope if it is a task workspace by layout ([TaskWorkspaces]), so `workspace.archive`,
     * `agent/skills` and an isolated worktree never are.
     *
     * @param root this task's workspace
     * @param policy the policy in force
     */
    fun taskWorkspaceRoots(root: Path, policy: AgentAccessPolicy): List<Path> =
        if (policy.unrestricted || !policy.allowTaskWorkspaceWrites) {
            emptyList()
        } else {
            TaskWorkspaces.writableRoots(currentWorkspace = root)
        }

    /**
     * The boundary this policy's file system and shell must enforce.
     *
     * Under [AgentAccessPolicy.unrestricted] the in-process boundary is a pass-through so the
     * task runs with the OS user's own permissions; every other policy keeps the workspace
     * boundary plus its `--add-dir` grants and the other tasks' workspaces it may write
     * ([taskWorkspaceRoots]).
     */
    private fun AgentAccessPolicy.boundaryOrUnrestricted(root: Path, taskWorkspaces: List<Path>): Authorizer =
        if (unrestricted) Authorizer.unrestricted() else boundaryAuthorizer(root, additionalDirs, taskWorkspaces)

    /**
     * The OS sandbox seam a task under [policy] must use, or `null` to keep the process-wide
     * `browser4.agent.sandbox` choice.
     *
     * One helper for every path that spawns a child process on the agent's behalf — `coding.shell`,
     * the build-only shell and `coding.runCode`: an unrestricted task has to be unsandboxed on all
     * of them, or "the OS sandbox is not applied" would hold for one path and not for another.
     */
    fun sandbox(policy: AgentAccessPolicy): ExecutionSandbox =
        if (policy.unrestricted) {
            ExecutionSandboxes.of("off")
        } else {
            ExecutionSandboxes.resolveForMode(policy.mode)
        }

    /**
     * One line for `coding.permissions`: which OS boundary this task actually has.
     *
     * Goals and enforcement are two different facts (2026-11-16: refusals claimed an OS boundary that
     * did not exist), so the line names the backend, the mode's goals, and whether a `net=off` request
     * is enforceable at all.
     */
    fun isolationSummary(policy: AgentAccessPolicy): String {
        val profile = IsolationProfile.forMode(policy.mode)
        val sandbox = runCatching { sandbox(policy) }.getOrNull()
        val backend = sandbox?.id ?: "off"
        val network = when {
            sandbox == null || backend == "off" -> "NOT enforced (no OS backend)"
            sandbox.enforcesNetwork -> "enforced"
            else -> "NOT enforced by this backend (it cannot refuse a socket)"
        }
        // Plan G9: an installation-level reason this backend's children will fail, e.g. a stale
        // AppContainer grant that makes a toolchain tree unreadable to a low-integrity token. The
        // note is informational — it never turns the line into a failure — but it is the only place
        // an operator looking at `coding.permissions` would otherwise not see it.
        val notes = runCatching { sandbox?.advisoryNotes().orEmpty() }.getOrDefault(emptyList())
        val summary = "OS sandbox: $backend — ${profile.describe()}; network: $network"
        return if (notes.isEmpty()) summary else summary + notes.joinToString("") { "\n" + it }
    }

}
