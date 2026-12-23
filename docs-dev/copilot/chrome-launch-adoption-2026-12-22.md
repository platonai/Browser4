# Chrome 通道启动：DevToolsActivePort 自启动与接管

日期：2026-12-22
关联：基库 issue [Browser4base#28](https://github.com/platonai/Browser4base/issues/28)

## 背景

`bin/tests/moli/run-channel-comparison.ps1 -Stage core` 的 chrome 基线阶段曾出现 50 例中
45 例失败（`Failed to start chrome process. alive: false, exit code: 0`），以及 39 例
`HtmlSnapshotScenariosE2ETest` 中 3 例 180s 读超时。

根因在基库 `pulsar-browser`（`ChromeLauncher` / `ChromeDestroyer`，详见 issue #28）：

- 就绪判据只看被 spawn 子进程的 stdout（`DevTools listening on …`），而 Chrome 159 在
  Windows 上把启动委托给另一进程：子进程立刻 `exit 0`，浏览器本体在同一 profile 上运行、
  写出 `<user-data-dir>/DevToolsActivePort` 并能应答 CDP；
- `checkExistingChromeProcess()` 以 pid 文件里的子进程 pid 判活，永远判死，清掉 port/pid/cdp
  标记，于是每次都走失败重试（5 次尝试，每次重试前 `killProcess()` 在本机约 8s 的
  PowerShell/CIM 扫描 + 固定 3s 等待，合计约 50s/次启动）；
- 同一 profile 上已有活浏览器时，第二次 `launch` 会各自重试，是并发会话卡死的来源；
- `ChromeDestroyer` 在 Windows 上无法按 profile 路径杀进程（`ProcessHandle.Info.commandLine()`
  为空；PowerShell 兜底 `.Replace('\\', '/')` 在 Kotlin raw string 中是两个字面反斜杠），
  `destroyForcibly()` 是静默 no-op。

基库 jar 不能直接改，因此接管与启动都在 Browser4 的 `DefaultBrowserFactory`（browser4-protocol）实现。

## 实现（三层）

文件：

- `browser4-core/browser4-protocol/src/main/kotlin/ai/platon/pulsar/protocol/browser/impl/DefaultBrowserFactory.kt`
- `browser4-core/browser4-protocol/src/main/kotlin/ai/platon/pulsar/protocol/browser/impl/RecoveredChromiumBrowser.kt`

`launchChromium()` 的顺序：

1. **启动前借用**：先 `attachPublishedBrowser()` 读 `DevToolsActivePort`；端口在听且 CDP
   能应答就直接返回该端口上的 `PulsarBrowser`，跳过任何启动。借用语义：不套回收包装，
   关闭时不杀进程（由最初启动它的会话回收）。
2. **自启动（fast path）**：`launchChromiumWithDevToolsEndpoint()` 自己 spawn Chromium：
   - `chromeOptions` 已由 stealth 层处理；补上基库 `ChromeLauncher` 会做的两件事：
     `settings.chromeArguments` 追加、无 GUI 主机强制 headless；
   - 参数 = `chromeOptions.toList()` + `--user-data-dir=<profile>`；端口不需要额外补，
     `ChromeOptions.remoteDebuggingPort` 的默认值就是 0；
   - 同 profile 用 JVM `ReentrantLock` + profile 内 `.browser4-launch.lock` 文件锁串行化；
     拿到锁后**再查一次**已发布端点，命中即借用（并发时另一个会话刚启动的浏览器不能被
     当成本次启动的产物，否则关闭时会误杀它），未命中才记录 mtime 快照并 spawn；
   - stdout/stderr 丢弃，轮询 `DevToolsActivePort`（只认本次启动之后写出的）并确认 CDP
     应答；子进程 `exit 0` 后给 8s 宽限（委托启动的浏览器通常 1–2s 内发布端点）；
   - 成功则返回 `RecoveredChromiumBrowser`（持有端口与浏览器 WS URL）。
   - 不适用于 `SYSTEM_DEFAULT` 占位 profile 和带 `supervisorProcess` 的启动，直接跳过。
3. **回退基库启动器**：fast path 返回 null 或抛错时，走原来的
   `PulsarBrowserLauncher.launch` / `ChromeLauncher.launch`，并保留失败后的
   `recoverRunningChromium()`（只接管本次尝试新写出的端点），其他错误原样抛出。

`RecoveredChromiumBrowser`（自启动与启动后接管共用）：

- `close()` / `destroyForcibly()` 回收进程；delegate 被别处关闭时 watcher 也会回收；
- 回收只在端点仍应答时执行（避免误杀后来同 profile 的新浏览器）；
- 先尝试 CDP `Browser.close`（经 `JdkWebSocketTransport` 连 `DevToolsActivePort` 第二行的
  ws 地址，跨平台且不依赖进程枚举）；仍监听时再 `launcher.destroyForcibly()` 兜底。

## 验证

- 单测：`DefaultBrowserFactoryRecoveryTest`（7）、`RecoveredChromiumBrowserTest`（5）。
- 参数与基库一致性核对：`applyConfiguredArguments()` 用的就是 `settings.chromeArguments`，
  落到 `ChromeOptions.rawArguments`，与自启动路径的 `addArguments` 同一条链路；`toList()`
  对同 key 折叠，重复追加不会产生重复参数。基库额外写的 port/pid/cdp 标记文件在仓库内没有
  生产代码读取，回退路径下由基库自行重建。
- 真实浏览器 E2E：`ChromiumProfileAdoptionE2ETest`（`E2E` + `RequiresBrowser` + `Slow`），3 例：
  1. headless：同 profile 连续两次 `DefaultBrowserFactory.launch`，断言第二次借用同一端口、
     不重写 `DevToolsActivePort`、关闭借用句柄不杀进程、关闭 owner 后端口关闭；
  2. GUI：同上，`headless=false`，无显示器环境自动 skip；
  3. 并发：两个 factory 实例同时 launch 同一 profile（`launch()` 的 `@Synchronized` 是实例级，
     真正起作用的只有 profile 锁），断言两者落在同一端口、恰好一个是
     `RecoveredChromiumBrowser`、关闭借用句柄不影响共享浏览器。

  ```bash
  ./mvnw.cmd -pl browser4-core/browser4-protocol test \
      -Dtest=ChromiumProfileAdoptionE2ETest -Dsurefire.excludedGroups=ManualOnly
  ```

  三例合计约 16s（此前经基库启动器单例就约 127s）。
- 通道集成：`CommandXSqlTest -Dbrowser.channel=chrome` 2/2 通过；日志显示
  `Launching Chromium …` → `Chromium is serving port …` 约 0.8s，结束后无残留 chrome。
- 通道对比：`pwsh bin/tests/moli/run-channel-comparison.ps1 -Stage core`
  （`target/comparison/20261222-105444`）→ 50/50 SAME-PASS，退出码 0。chrome 基线
  `HtmlSnapshotScenariosE2ETest` 39 例耗时 191.9s（自启动前 2433s），chrome 阶段五类测试合计
  约 360s（约 6 分钟，原约 40 分钟）；moli 候选同批 338s；结束后 `PULSAR_CHROME` 下残留
  chrome 为 0。

## 已知限制 / 移除条件

- 走 fast path 时冷启动约 1–2s；只有回退基库启动器的场景（`SYSTEM_DEFAULT`、supervisor、
  fast path 失败）仍会耗基库 5 次重试。
- 上游 [Browser4base#28](https://github.com/platonai/Browser4base/issues/28) 修复并发布后：
  可移除 `launchChromiumWithDevToolsEndpoint` / `attachPublishedBrowser` /
  `recoverRunningChromium` / `RecoveredChromiumBrowser` 及对应测试，恢复单一基库启动路径；
  `ChromiumProfileAdoptionE2ETest` 可简化成通用的「同 profile 两次 launch」回归。
- 通道对比脚本仍是手动验证，入口与用法见 `bin/tests/moli/run-channel-comparison.ps1` 与
  `docs-dev/copilot/moli/moli-vs-chrome-test-methodology-2026-12-19.md`；如接入定期任务，
  建议独立 nightly/每周任务而非 PR 门禁。
