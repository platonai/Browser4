package ai.platon.pulsar.protocol.browser.impl

import ai.platon.browser4.behavior.BrowserBehavior
import ai.platon.browser4.behavior.stealth.StealthLaunchContext
import ai.platon.browser4.common.B4Constants
import ai.platon.pulsar.api.ChromeOptions
import ai.platon.pulsar.api.LauncherOptions
import ai.platon.pulsar.api.Browser
import ai.platon.pulsar.api.BrowserId
import ai.platon.pulsar.api.BrowserLauncher
import ai.platon.pulsar.api.model.BrowserLaunchException
import ai.platon.pulsar.api.model.BrowserSettings
import ai.platon.pulsar.api.manage.AbstractBrowserFactory
import ai.platon.pulsar.chrome.ChromeLauncher
import ai.platon.pulsar.chrome.PulsarBrowser
import ai.platon.pulsar.chrome.manage.PulsarBrowserLauncher
import ai.platon.pulsar.chrome.util.ChromeLaunchException
import ai.platon.pulsar.common.AppPaths
import ai.platon.pulsar.common.Runtimes
import ai.platon.pulsar.common.browser.BrowserType
import ai.platon.pulsar.common.config.ImmutableConfig
import ai.platon.pulsar.protocol.browser.resolver.BrowserBinaryResolver
import ai.platon.pulsar.protocol.browser.resolver.BrowserBinaryResolverRegistry
import org.slf4j.LoggerFactory
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * 统一的浏览器启动工厂。
 *
 * 所有浏览器启动（Chrome / Edge / Brave / Ego Lite / Lightpanda / …）都经由此单入口。
 * 工厂根据 [BrowserBinaryResolver.isChromiumBased] 分流：
 *
 * | resolver.isChromiumBased | resolver.resolveBinary() | 启动路径 |
 * | ------------------------- | ------------------------- | -------- |
 * | true | null | 先自启动（DevToolsActivePort），再回退 PulsarBrowserLauncher.launch（外部库查找 Chrome 二进制） |
 * | true | 有路径 | 先自启动（DevToolsActivePort），再回退 ChromeLauncher.launch（Chromium 参数拼接） |
 * | false | 不关心 | ProcessBuilder 启动 resolver.buildCdpStartCommand() → 等待端口 → launcher.connect |
 *
 * Chromium 自启动路径（[launchChromiumWithDevToolsEndpoint]）自己 spawn 浏览器并从
 * `<user-data-dir>/DevToolsActivePort` 接管，不走基库 `ChromeLauncher.launch` 的
 * stdout 判据与 5 次重试循环（见 Browser4base#28）；失败时回退基库启动器，语义不变。
 *
 * 新增 Chromium 衍生浏览器（Edge / Brave / Vivaldi …）不需要写 Kotlin 代码 ——
 * 在 application.properties 加 `browser.channel.<name>.*` 配置块即可（resolver registry
 * 会构造 ConfigDrivenBrowserResolver，isChromiumBased 默认 true，二进制走 install-dirs）。
 *
 * 新增非 Chromium 浏览器（如 Lightpanda）需要两步：
 * 1. 实现 [BrowserBinaryResolver]，override isChromiumBased = false 并实现
 *    buildCdpStartCommand() 返回该浏览器的 CDP server 启动命令
 * 2. 在 built-in 列表注册（或走 ConfigDrivenBrowserResolver 的 engine.type 配置）
 */
class DefaultBrowserFactory(
    conf: ImmutableConfig = ImmutableConfig(loadDefaults = true),
    settings: BrowserSettings = BrowserSettings(conf)
) : AbstractBrowserFactory(conf, settings) {
    private val logger = LoggerFactory.getLogger(DefaultBrowserFactory::class.java)
    private val launcher: BrowserLauncher = PulsarBrowserLauncher()

    constructor(conf: ImmutableConfig) : this(conf, BrowserSettings(conf))

    @Synchronized
    override fun launch(
        browserId: BrowserId, launcherOptions: LauncherOptions, launchOptions: ChromeOptions
    ): Browser {
        require(!browserId.isExternal) { "External browser is not allowed: $browserId" }

        val channel = launcherOptions.settings.config.get(B4Constants.BROWSER_CHANNEL)
        val resolver = BrowserBinaryResolverRegistry.select(channel)

        // Stealth 层由 resolver 决定是否启用（指纹浏览器自己 manage 反检测，不应注入）
        val stealth = BrowserBehavior.stealth(launcherOptions.settings.config)
        stealth.applyLaunchOptions(
            StealthLaunchContext(launchOptions, launcherOptions.settings, channel)
        )

        // postLaunchHook 只对 Chromium 有意义（写 Profile Preferences），非 Chromium 走空实现
        resolver.postLaunchHook(browserId.userDataDir)

        return if (!resolver.isChromiumBased) {
            launchNonChromium(resolver, browserId, launcherOptions)
        } else {
            launchChromium(resolver, browserId, launcherOptions, launchOptions)
        }
    }

    @Synchronized
    override fun connect(browserType: BrowserType, port: Int, settings: BrowserSettings): Browser =
        launcher.connect(port, settings)

    // ------------------------------------------------------------------
    // Chromium 内核启动路径
    // ------------------------------------------------------------------

    private fun launchChromium(
        resolver: BrowserBinaryResolver,
        browserId: BrowserId,
        launcherOptions: LauncherOptions,
        launchOptions: ChromeOptions,
    ): Browser {
        // Reuse the browser that already serves this profile instead of launching a second one.
        // The launcher's own "existing process" check keys on the recorded pid, which is dead while
        // the browser keeps running, so launching again burns its retry budget AND kills the live
        // browser through isZombie()/destroyForcibly() — the session driving that browser then hangs
        // until its client times out. Borrowed: whoever launched it reaps it, this session does not.
        attachPublishedBrowser(browserId, launcherOptions, publishedAfter = null)?.let { attached ->
            logger.info(
                "Reusing the browser already serving this profile | {} | port {}",
                browserId, attached.browser.port
            )
            return attached.browser
        }

        // A resolver that cannot find its binary fails loudly (e.g. CloakBrowser, whose
        // narrow binary would otherwise fall back to the system Chrome and run a
        // different browser under the requested channel). Surface that as a launch
        // error with the resolver's own guidance intact.
        val binary = try {
            resolver.resolveBinary(launcherOptions.settings.config)
        } catch (e: IllegalStateException) {
            throw BrowserLaunchException("$browserId, message: ${e.message}", e)
        }

        // Chromium can hand the launch to another process: the child the launcher holds exits 0
        // while the browser keeps running on the same profile and publishes its endpoint in
        // <user-data-dir>/DevToolsActivePort. Remember what this profile had published before the
        // attempt, so only an endpoint written by THIS attempt can be adopted below.
        val publishedBefore = devToolsActivePortModifiedTime(browserId.userDataDir)

        // Fast path: spawn Chromium ourselves and connect through the published endpoint. This
        // avoids the base launcher's stdout-based readiness check and its retry loop (which waits
        // for a "DevTools listening on …" line the delegated child never prints, then sleeps and
        // kills on every retry: ~50 s per launch on Windows, Browser4base#28).
        launchChromiumWithDevToolsEndpoint(binary, browserId, launcherOptions, launchOptions)
            ?.let { return it }

        // Fallback: the base launcher, keeping its behaviour and error semantics for the cases the
        // fast path deliberately does not handle (system default browser, supervisor process,
        // binaries the base launcher resolves itself, or a failed fast attempt).
        if (binary == null) {
            // resolver 返回 null（Chrome），让 PulsarBrowserLauncher 从外部库默认查找
            return try {
                launcher.launch(browserId, launcherOptions, launchOptions)
            } catch (e: BrowserLaunchException) {
                recoverRunningChromium(browserId, launcherOptions, publishedBefore) ?: throw e
            }
        }

        val chromeLauncher = ChromeLauncher(browserId.userDataDir, launcherOptions)
        val service = try {
            chromeLauncher.launch(binary, launchOptions)
        } catch (e: ChromeLaunchException) {
            return recoverRunningChromium(browserId, launcherOptions, publishedBefore)
                ?: throw BrowserLaunchException("$browserId, message: ${e.message}", e)
        }
        return PulsarBrowser(browserId, service, launcherOptions.settings, chromeLauncher)
    }

    /**
     * Launch Chromium ourselves and connect to the endpoint it publishes in
     * `<user-data-dir>/DevToolsActivePort`, or null when this path does not apply or the browser
     * never became usable (the caller then falls back to the base launcher).
     *
     * Why not the base launcher: its readiness check waits for a `DevTools listening on …` line on
     * the stdout of the child it spawned. When Chromium delegates startup (Chrome 159 on Windows:
     * the child exits 0, the browser keeps running), that line never comes, so every launch fails
     * 5 times with a kill + 3 s sleep between attempts — about 50 s per launch. Reading the
     * published endpoint is what Playwright/Puppeteer do and works on every platform.
     *
     * The returned browser is wrapped in [RecoveredChromiumBrowser]: the process handle belongs to
     * the child, which may already be gone, so teardown goes through the endpoint (CDP close, then
     * the launcher's profile kill).
     */
    private fun launchChromiumWithDevToolsEndpoint(
        resolverBinary: Path?,
        browserId: BrowserId,
        launcherOptions: LauncherOptions,
        launchOptions: ChromeOptions,
    ): Browser? {
        val userDataDir = browserId.userDataDir
        // The system-default mode opens the user's daily browser, which has no profile dir of ours
        // to publish an endpoint in; a supervisor wraps the launch command. Both stay on the base path.
        if (userDataDir.startsWith(AppPaths.SYSTEM_DEFAULT_BROWSER_DATA_DIR_PLACEHOLDER)) {
            return null
        }
        if (launcherOptions.supervisorProcess != null) {
            return null
        }

        val binary = resolverBinary ?: runCatching { ChromeLauncher.searchChromeBinary() }.getOrNull() ?: return null
        if (!Files.isRegularFile(binary)) {
            return null
        }

        return try {
            withProfileLaunchLock(userDataDir) {
                // Re-check under the lock: another session may have launched this profile while we
                // were waiting for it. Spawning then would only start a Chromium that forwards to
                // the existing one and exits, and the endpoint we would attach to belongs to that
                // other session, not to us — borrowing keeps it out of our reaping.
                attachPublishedBrowser(browserId, launcherOptions, publishedAfter = null)?.let { attached ->
                    logger.info(
                        "Reusing the browser already serving this profile | {} | port {}",
                        browserId, attached.browser.port
                    )
                    return@withProfileLaunchLock attached.browser
                }

                // Only an endpoint published after this moment belongs to the attempt below.
                val publishedBefore = devToolsActivePortModifiedTime(userDataDir)
                spawnAndAttachChromium(binary, browserId, launcherOptions, launchOptions, publishedBefore)
            }
        } catch (e: Exception) {
            logger.warn(
                "Failed to launch Chromium through its DevTools endpoint for {} - falling back to the launcher | {}",
                browserId, e.message
            )
            null
        }
    }

    private fun spawnAndAttachChromium(
        binary: Path,
        browserId: BrowserId,
        launcherOptions: LauncherOptions,
        launchOptions: ChromeOptions,
        publishedBefore: Long?,
    ): Browser? {
        val userDataDir = browserId.userDataDir
        val settings = launcherOptions.settings

        // The base launcher applies the configured extra arguments and forces headless on hosts
        // without a GUI. This path bypasses it, so it has to do the same.
        val configuredArguments = settings.chromeArguments
        if (configuredArguments.isNotEmpty()) {
            launchOptions.addArguments(configuredArguments)
        }
        if (Runtimes.hasOnlyHeadlessBrowser()) {
            launchOptions.headless = true
        }

        // ChromeOptions already emits --remote-debugging-port=0 (its field default) unless the
        // config file sets another port, which is passed through like any other raw argument.
        val arguments = launchOptions.toList().toMutableList()
        arguments += "--user-data-dir=$userDataDir"

        Files.createDirectories(userDataDir)
        val process = try {
            ProcessBuilder(listOf(binary.toString()) + arguments)
                .directory(userDataDir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
        } catch (e: IOException) {
            logger.info("Failed to spawn Chromium {} for {} | {}", binary, browserId, e.message)
            return null
        }

        logger.info("Launching Chromium for {} with pid {} | {}", browserId, process.pid(), userDataDir)

        val deadline = System.currentTimeMillis() + launcherOptions.startupWaitTime.toMillis()
        var childExitedAt: Long? = null
        while (System.currentTimeMillis() < deadline) {
            attachPublishedBrowser(browserId, launcherOptions, publishedBefore)?.let { attached ->
                logger.info(
                    "Chromium is serving port {} for {} | {}",
                    attached.browser.port, browserId, userDataDir
                )
                return RecoveredChromiumBrowser(
                    attached.browser,
                    ChromeLauncher(userDataDir, launcherOptions),
                    attached.endpoint.webSocketUrl(),
                )
            }

            if (!process.isAlive) {
                val exitCode = runCatching { process.exitValue() }.getOrDefault(-1)
                if (exitCode != 0) {
                    logger.info(
                        "Chromium for {} exited with code {} without publishing a DevTools endpoint",
                        browserId, exitCode
                    )
                    return null
                }
                // Exit code 0 with an endpoint still to come is the delegated start: the browser
                // keeps running in another process. Give it a grace window to publish, then stop
                // waiting so the caller can fall back instead of burning the whole startup budget.
                val exitedAt = childExitedAt ?: System.currentTimeMillis().also { childExitedAt = it }
                if (System.currentTimeMillis() - exitedAt >= CHILD_EXITED_STARTUP_GRACE_MILLIS) {
                    logger.info(
                        "Chromium process for {} exited and published no DevTools endpoint within {} ms",
                        browserId, CHILD_EXITED_STARTUP_GRACE_MILLIS
                    )
                    return null
                }
            }

            try {
                Thread.sleep(DEVTOOLS_ENDPOINT_POLL_INTERVAL_MILLIS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                runCatching { process.destroyForcibly() }
                return null
            }
        }

        logger.info("Chromium for {} did not publish a DevTools endpoint within {} ms", browserId, launcherOptions.startupWaitTime)
        runCatching { process.destroyForcibly() }
        return null
    }

    /**
     * Serialize launches of the same profile inside this JVM and across processes.
     *
     * The base launcher holds a lock on the user data dir for the whole launch; this path replaces
     * it, so two sessions (or two Browser4 processes) must not spawn Chromium on the same profile
     * at once — the second Chrome would just forward to the first and exit.
     */
    private fun <T> withProfileLaunchLock(userDataDir: Path, block: () -> T): T {
        val key = userDataDir.toAbsolutePath().normalize().toString()
        val jvmLock = profileLaunchLocks.computeIfAbsent(key) { ReentrantLock() }
        jvmLock.lock()
        try {
            Files.createDirectories(userDataDir)
            FileChannel.open(
                userDataDir.resolve(PROFILE_LAUNCH_LOCK_FILE_NAME),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE,
            ).use { channel ->
                val fileLock = channel.lock()
                try {
                    return block()
                } finally {
                    runCatching { fileLock.release() }
                }
            }
        } finally {
            jvmLock.unlock()
        }
    }

    /**
     * Adopt a Chromium process that is already serving this profile although the launcher reported
     * a failed start, or null when there is nothing usable to adopt.
     *
     * Observed with Chrome 159 on Windows: the spawned child exits with code 0 right away while the
     * browser itself keeps the profile, writes `<user-data-dir>/DevToolsActivePort` and answers CDP
     * on that port. The launcher waits for a "DevTools listening on …" line on the stdout of the
     * (already dead) child, never sees one, and reports `Failed to start chrome process`. Taking
     * that at face value fails every session although a perfectly usable browser is up.
     *
     * Deliberately conservative: only an endpoint this attempt published ([publishedBefore]) that
     * answers CDP is adopted. Every other failure keeps the original exception and its message.
     */
    private fun recoverRunningChromium(
        browserId: BrowserId,
        launcherOptions: LauncherOptions,
        publishedBefore: Long?,
    ): Browser? {
        val attached = attachPublishedBrowser(browserId, launcherOptions, publishedBefore)
        if (attached == null) {
            logger.warn(
                "The launch for {} failed and no browser it published could be adopted | {}",
                browserId, browserId.userDataDir
            )
            return null
        }

        logger.warn(
            "The Chromium process launched for {} exited, but the browser is serving port {} - adopting it | {}",
            browserId, attached.browser.port, browserId.userDataDir
        )
        return RecoveredChromiumBrowser(
            attached.browser,
            ChromeLauncher(browserId.userDataDir, launcherOptions),
            attached.endpoint.webSocketUrl(),
        )
    }

    /**
     * Attach to the DevTools endpoint published for this profile, or null when there is none that
     * answers CDP.
     *
     * Only an endpoint that is actually reachable and answering is accepted: a leftover
     * `DevToolsActivePort` names a port that now belongs to some unrelated process, and attaching a
     * session to that would be worse than launching.
     */
    private fun attachPublishedBrowser(
        browserId: BrowserId,
        launcherOptions: LauncherOptions,
        publishedAfter: Long?,
    ): AttachedBrowser? {
        val endpoint = readPublishedDevToolsEndpoint(browserId.userDataDir, publishedAfter) ?: return null
        val port = endpoint.port
        if (!isPortOpen(CHROMIUM_DEVTOOLS_HOST, port)) {
            logger.debug("DevToolsActivePort names port {}, but nothing is listening there", port)
            return null
        }

        val browser = runCatching { PulsarBrowser(port, browserId, launcherOptions.settings) }
            .onFailure { logger.debug("Failed to attach to the browser on port {} | {}", port, it.message) }
            .getOrNull() ?: return null

        if (!awaitConnected(browser, CHROMIUM_RECOVERY_READY_TIMEOUT_MILLIS)) {
            logger.debug("Port {} is listening but the browser does not answer CDP", port)
            runCatching { browser.close() }
            return null
        }
        return AttachedBrowser(browser, endpoint)
    }

    /** A browser attached to the endpoint the profile published, with the endpoint it came from. */
    private class AttachedBrowser(val browser: PulsarBrowser, val endpoint: PublishedDevToolsEndpoint)

    /** Wait until the attached browser answers CDP, so an open port alone is not accepted. */
    private fun awaitConnected(browser: PulsarBrowser, timeoutMillis: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (browser.isConnected) return true
            try {
                Thread.sleep(150)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return browser.isConnected
    }

    // ------------------------------------------------------------------
    // 非 Chromium 内核启动路径（Lightpanda / 未来 Rust/Go 浏览器 …）
    // ------------------------------------------------------------------

    /**
     * 启动非 Chromium 浏览器。
     *
     * 流程：
     * 1. 工厂分配一个空闲端口（Chromium 让 ChromeLauncher 处理，非 Chromium 必须自己拿）
     * 2. 调 [resolver.buildCdpStartCommand] 拿到命令行
     * 3. ProcessBuilder 拉起进程
     * 4. 轮询等待端口就绪
     * 5. launcher.connect() 连上去
     * 6. 注册 JVM shutdown hook，防止进程成为孤儿
     *
     * 这条分支**不硬编码任何浏览器名称**，新增一个非 Chromium 浏览器只需：
     * - 让 resolver override isChromiumBased = false
     * - 让 resolver 实现 buildCdpStartCommand
     */
    private fun launchNonChromium(
        resolver: BrowserBinaryResolver,
        browserId: BrowserId,
        launcherOptions: LauncherOptions,
    ): Browser {
        val config = launcherOptions.settings.config

        // 1. 分配空闲端口 + 确定 host
        val port = pickFreePort()
        val host = config.get("browser.cdp.host")?.trim()?.takeIf { it.isNotEmpty() } ?: "127.0.0.1"

        // 2. 让 resolver 构建启动命令
        val command = resolver.buildCdpStartCommand(host, port, config, browserId.userDataDir)
            ?: throw BrowserLaunchException(
                "Resolver '${resolver.id}' 声明 isChromiumBased=false 但 buildCdpStartCommand 返回 null"
            )

        logger.info("Launching non-Chromium browser '{}': {}", resolver.id, command.joinToString(" "))

        // 3. 拉起进程。引擎自己的控制台是它解释启动失败的唯一地方（"profile is already
        //    locked"、参数不被支持、启动即崩溃……），因此把它落到文件里而不是丢掉：丢掉之后
        //    每次失败都只剩一句误导性的 "did not become ready within 15s"，真正的原因（例如
        //    上一个引擎进程仍占着 profile 锁）永远看不到。
        val consoleLog = browserId.userDataDir.resolve(ENGINE_CONSOLE_LOG_FILE_NAME)
        val process: Process = try {
            Files.createDirectories(browserId.userDataDir)
            rotateEngineConsoleLog(consoleLog)
            ProcessBuilder(command)
                .directory(browserId.userDataDir.toFile())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(consoleLog.toFile()))
                .start()
        } catch (e: IOException) {
            throw BrowserLaunchException(
                "Failed to start '${resolver.id}' (command: ${command.joinToString(" ")}): ${e.message}", e
            )
        }

        // 4. 等待 CDP 端口就绪（最多 15s）。子进程中途退出时立即失败——一个已经死掉的引擎
        //    不会再打开端口，把 15s 等满只是把真实原因往后推，还会让上层的重试成倍放大成本。
        val ready = waitForPort(host, port, process, timeoutMs = 15_000)
        if (!ready) {
            val detail = engineStartFailureDetail(process, consoleLog)
            if (!process.isAlive) {
                throw BrowserLaunchException(
                    "'${resolver.id}' exited before opening CDP $host:$port$detail"
                )
            }
            process.destroyForcibly()
            throw BrowserLaunchException(
                "'${resolver.id}' did not become ready on $host:$port within 15s$detail. " +
                    "Command: ${command.joinToString(" ")}"
            )
        }

        // 5. JVM 退出时确保杀掉子进程（兜底）。句柄同时交给返回的 Browser：
        //    close() 才是常规回收路径，shutdown hook 只负责 JVM 退出这种极端情况。
        val shutdownHook = registerShutdownHook(process, resolver.id)

        logger.info("'{}' ready on {}:{} (pid={})", resolver.id, host, port, process.pid())

        // 6. 连接。连接失败必须就地回收子进程，否则一次失败就是一次进程泄漏。
        //    resolver 可以先接管：没有 Chromium HTTP 发现链路（/json/new、/devtools/page）
        //    的引擎（lightpanda）在这里构造自己的 Browser；返回 null 时沿用默认链路。
        val browser = try {
            resolver.connectCdp(browserId, host, port, launcherOptions.settings)
                ?: launcher.connect(port, launcherOptions.settings)
        } catch (e: Exception) {
            runCatching { process.destroyForcibly() }
            throw BrowserLaunchException(
                "Failed to connect the '${resolver.id}' session (pid=${process.pid()}): ${e.message}", e
            )
        }

        // The returned browser carries the process handle: unlike Chromium (ChromeLauncher owns
        // the child), nothing else in the product can reap this engine on close().
        return NonChromiumBrowser(browser, process, resolver.id, shutdownHook)
    }

    // ------------------------------------------------------------------
    // 辅助方法（非 Chromium 启动专用）
    // ------------------------------------------------------------------

    /** 在 OS 分配一个空闲端口，立即释放。 */
    private fun pickFreePort(): Int {
        val port: Int = ServerSocket(0).use { it.localPort }
        return port
    }

    /**
     * 轮询等待 CDP 端口开始监听，[process] 一退出就返回 false。
     *
     * 启动期死亡的引擎不会再监听端口：继续等满超时既延迟了报错，也让上层的每次重试都白等
     * 一个完整超时（实测一个 batch 步骤因此膨胀到 91 s）。
     */
    internal fun waitForPort(host: String, port: Int, process: Process, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (isPortOpen(host, port)) return true
            if (hasFailedStart(process)) return false
            Thread.sleep(150)
        }
        return false
    }

    /**
     * 启动期已经失败的引擎：进程退出且退出码非 0。
     *
     * 退出码为 0 的"委派式启动"（包装脚本拉起真正的引擎后自己退出）不算失败——端口可能还在
     * 后面，继续等；只有非 0 退出才意味着它再也不会打开端口。
     */
    private fun hasFailedStart(process: Process): Boolean {
        if (process.isAlive) return false
        return runCatching { process.exitValue() }.getOrDefault(-1) != 0
    }

    /**
     * 引擎启动失败的具体原因：退出状态 + 它自己写下的最后几行控制台输出。
     *
     * 没有这段信息时，"profile 已被占用 / 参数不支持 / 启动即崩溃" 三种完全不同的故障在日志
     * 里长得一模一样（都只是 15 s 超时），排查只能靠猜。
     */
    internal fun engineStartFailureDetail(process: Process, consoleLog: Path): String {
        val status = if (process.isAlive) {
            "still running"
        } else {
            "exited with code ${runCatching { process.exitValue() }.getOrDefault(-1)}"
        }
        val tail = readConsoleLogTail(consoleLog)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .takeLast(ENGINE_CONSOLE_TAIL_LINES)
        val console = tail.joinToString(" | ").ifBlank { "(no console output)" }
        return " [$status; console: $consoleLog]: $console"
    }

    /**
     * Keep the engine console log bounded: it is appended to on every launch, so a long-lived
     * profile would otherwise grow without limit.
     *
     * The previous generation is kept as `<name>.1` rather than truncated: the log exists to
     * explain a failed launch, and the failure that matters may be the one before this start.
     */
    internal fun rotateEngineConsoleLog(consoleLog: Path) {
        val size = runCatching { Files.size(consoleLog) }.getOrDefault(0L)
        if (size <= ENGINE_CONSOLE_LOG_MAX_BYTES) return
        val previous = consoleLog.resolveSibling("$ENGINE_CONSOLE_LOG_FILE_NAME.1")
        runCatching { Files.deleteIfExists(previous) }
        runCatching { Files.move(consoleLog, previous, StandardCopyOption.REPLACE_EXISTING) }
    }

    /**
     * Last [ENGINE_CONSOLE_TAIL_BYTES] of [consoleLog] as lines.
     *
     * Only the tail is read: the file is grown by a child process whose lifetime is not
     * bounded, and the failure message needs its last few lines, not all of them.
     */
    private fun readConsoleLogTail(consoleLog: Path): List<String> {
        if (!Files.exists(consoleLog)) return emptyList()
        return runCatching {
            RandomAccessFile(consoleLog.toFile(), "r").use { file ->
                val length = file.length()
                val start = (length - ENGINE_CONSOLE_TAIL_BYTES).coerceAtLeast(0L)
                file.seek(start)
                val buffer = ByteArray((length - start).toInt())
                file.readFully(buffer)
                val lines = String(buffer, Charsets.UTF_8).split('\n')
                // A window that starts mid-file may start mid-line (and mid-character);
                // drop that partial first line.
                if (start > 0) lines.drop(1) else lines
            }
        }.getOrDefault(emptyList())
    }

    private fun isPortOpen(host: String, port: Int): Boolean {
        return try {
            Socket().use { it.connect(InetSocketAddress(host, port), 500); true }
        } catch (_: IOException) {
            false
        }
    }

    /**
     * Register a JVM-exit backstop for a non-Chromium child process and return the hook.
     *
     * [NonChromiumBrowser.close] removes the hook once it reaped the process itself; without
     * that removal a long-lived JVM would accumulate one hook per launched session.
     */
    private fun registerShutdownHook(process: Process, browserId: String): Thread {
        val hook = Thread(Runnable {
            runCatching {
                if (process.isAlive) {
                    process.destroyForcibly()
                    process.waitFor(3, TimeUnit.SECONDS)
                    logger.info("Shutdown hook terminated '{}' pid={}", browserId, process.pid())
                }
            }
        }, "browser4-shutdown-$browserId-${runCatching { process.pid() }.getOrDefault(-1L)}")
        Runtime.getRuntime().addShutdownHook(hook)
        return hook
    }

    private companion object {
        /** Per-profile JVM locks behind [withProfileLaunchLock], shared by every factory instance. */
        val profileLaunchLocks = ConcurrentHashMap<String, ReentrantLock>()
    }
}

/** Endpoint file Chromium writes into its user data dir when launched with `--remote-debugging-port=0`. */
private const val DEVTOOLS_ACTIVE_PORT_FILE_NAME = "DevToolsActivePort"

/** Host that file names: the DevTools endpoint is loopback-only. */
private const val CHROMIUM_DEVTOOLS_HOST = "127.0.0.1"

/** How long an adopted browser is given to answer CDP before the launch failure stands. */
private const val CHROMIUM_RECOVERY_READY_TIMEOUT_MILLIS = 5_000L

/** File inside the profile that serializes Chromium launches in this JVM and across processes. */
private const val PROFILE_LAUNCH_LOCK_FILE_NAME = ".browser4-launch.lock"

/** How often the self-launch path checks whether Chromium published its DevTools endpoint. */
private const val DEVTOOLS_ENDPOINT_POLL_INTERVAL_MILLIS = 100L

/**
 * How long a delegated start is given to publish its endpoint after the spawned child exited 0:
 * the browser is alive in another process and normally publishes within a second or two.
 */
private const val CHILD_EXITED_STARTUP_GRACE_MILLIS = 8_000L

/**
 * 非 Chromium 引擎的控制台日志，写在它自己的 profile 目录内。
 *
 * 引擎是解释启动失败的唯一权威（profile 锁冲突、参数不支持、启动即崩溃），这段输出必须可回读，
 * 否则启动失败只能报成一句没有信息的超时。
 */
private const val ENGINE_CONSOLE_LOG_FILE_NAME = "browser4-engine-console.log"

/** 启动失败时引用引擎控制台的最后多少行：够看清原因，又不至于把日志淹掉。 */
private const val ENGINE_CONSOLE_TAIL_LINES = 8

/** 引擎控制台日志超过这个大小就在下次启动前轮转，避免长跑 profile 无限增长。 */
private const val ENGINE_CONSOLE_LOG_MAX_BYTES = 5L * 1024 * 1024

/** 读取引擎控制台尾部时最多读多少字节：失败说明只需要最后几行。 */
private const val ENGINE_CONSOLE_TAIL_BYTES = 64L * 1024

/** Last modification time of `<userDataDir>/DevToolsActivePort`, or null when it does not exist. */
internal fun devToolsActivePortModifiedTime(userDataDir: Path): Long? =
    runCatching { Files.getLastModifiedTime(userDataDir.resolve(DEVTOOLS_ACTIVE_PORT_FILE_NAME)).toMillis() }
        .getOrNull()

/** The DevTools endpoint Chromium published in `<userDataDir>/DevToolsActivePort`. */
internal data class PublishedDevToolsEndpoint(val port: Int, val webSocketPath: String?) {

    /** Browser-level WebSocket URL of the endpoint, e.g. `ws://127.0.0.1:9222/devtools/browser/<id>`. */
    fun webSocketUrl(): String? =
        webSocketPath?.let { "ws://$CHROMIUM_DEVTOOLS_HOST:$port$it" }
}

/**
 * The DevTools endpoint Chromium published in `<userDataDir>/DevToolsActivePort`, or null.
 *
 * The file holds the port on its first line and the browser WebSocket path on the second. When
 * [publishedAfter] is given, a file written at or before that moment is a leftover from an earlier
 * launch and is ignored: attaching to it would attach to whatever process owns that port today.
 */
internal fun readPublishedDevToolsEndpoint(userDataDir: Path, publishedAfter: Long?): PublishedDevToolsEndpoint? {
    val published = devToolsActivePortModifiedTime(userDataDir) ?: return null
    if (publishedAfter != null && published <= publishedAfter) {
        return null
    }
    val lines = runCatching { Files.readAllLines(userDataDir.resolve(DEVTOOLS_ACTIVE_PORT_FILE_NAME)) }
        .getOrNull() ?: return null
    val port = lines.firstOrNull()?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: return null
    val webSocketPath = lines.getOrNull(1)?.trim()?.takeIf { it.startsWith("/") }
    return PublishedDevToolsEndpoint(port, webSocketPath)
}

/** The DevTools port Chromium published in `<userDataDir>/DevToolsActivePort`, or null. */
internal fun readPublishedDevToolsPort(userDataDir: Path, publishedAfter: Long?): Int? =
    readPublishedDevToolsEndpoint(userDataDir, publishedAfter)?.port
