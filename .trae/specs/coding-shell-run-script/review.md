# coding.shell 一次调用写文件 + 执行脚本 — 独立审查

- 审查对象：`coding.shell` 新增 `script` / `scriptPath` / `interpreter`
- 审查方式：独立只读审查（sub-agent，`Explore`），对照 `spec.md` 的 FR/AC 与
  `docs-dev/copilot/coding-shell-large-script-evaluation-2026-11-22.md`
- 结论：**ROUND-2 VERDICT: PASS**；转义/编码复查 **ROUND-3 VERDICT: PASS**（均 0 BLOCKING / 0 MAJOR）；
  真机 e2e **Round 4：A21 PASS、A22 SKIP（needs POSIX）**

## 审查范围

| 文件 | 角色 |
|---|---|
| `browser4-coding/.../CodingAgentShell.kt` | `executeFile`、解释器解析、路径 quoting、执行形状门 |
| `browser4-agentic/.../CodingToolExecutor.kt` | `shell` ToolSpec、参数互斥、写文件、默认 `.b4scratch` |
| `browser4-coding/.../CodingAgentShellScriptFileTest.kt` | 多行 / 失败路径 / 解释器映射 |
| `browser4-coding/.../CodingAgentShellCommandLimitTest.kt` | 超长 / Windows 多行 / `isAllowed` 不变 |
| `browser4-agentic/.../CodingToolExecutorTest.kt` | 参数映射、互斥、写失败短路 |
| `browser4-agentic/.../CodingToolExecutorScriptTest.kt` | 真实 fs + shell 端到端 |
| `cli/browser4-cli/src/{commands.rs,main.rs}` | CLI 选项与 `--script-file` 解析 |
| `skills/browser4-coding/SKILL.md`、`skills/browser4-cli/references/shell-quoting.md`、评估文档 | 文档 |

## 审查问题与回答

1. **路径越界 / 受保护 / 凭证**：`executeFile` 先 `normalize()`，再检查 workspace 边界
   （`allowExternalAccess=false`）、`protectedRoots`、`SensitivePaths.isRefused`、存在性与
   普通文件；与旧 `coding.write` + `coding.shell("sh file")` 相比更集中，未发现新逃逸面。
2. **解释器校验**：`interpreterPrefixFor` 的结果走 `validateCommand` +
   `operatorScopeViolation` + `recordScopeAdvisories`，与 `execute` 的命令校验链一致。
3. **形状门不影响策略**：执行形状门只挂在 `execute` / `executeRaw`，`isAllowed` / `explain`
   仍只做策略判断；`CodingAgentShellCommandLimitTest.isAllowedKeepsItsPolicyMeaning` 固化该差异。
4. **写失败不执行**：写返回值不以 `✓` 开头时直接返回；mock 测试断言
   `executeFile` 零调用，端到端测试断言无副产物，不存在执行 stale file 的路径。
5. **测试有效性**：多行测试断言两个副产物都存在（不是只看 exit 0）；超长测试构造
   >12,000 字符脚本并断言输出文件体积，证明脚本没有走命令行。
6. **CLI / MCP 透传**：CLI 在 `command` 缺失时不再发送 `command: ""`；
   `scriptFile` 仅在 CLI 进程内解析，随后从参数中删除；MCP 侧走同一 executor，无需改 alias。

## Round 1 发现

无 BLOCKING / MAJOR。两项 MINOR（自查补充，均已修复）：

| # | 严重级 | 位置 | 问题 | 修复 |
|---|---|---|---|---|
| M1 | MINOR | `CodingAgentShell.kt` `SCRIPT_INTERPRETERS` 的 KDoc | 注释称 “`null` means use the platform shell”，但映射表从不含 `null`，误导读者 | 改为 “an unknown extension falls through”，与 `interpreterPrefixFor` 的 fallback 一致 |
| M2 | MINOR | `CodingToolExecutorScriptTest.kt` | FR-8 要求 `workingDir` 与 `command` 语义一致，但缺少该分支测试 | 新增 `workingDirIsHonored`：脚本写入 `workspace/sub/wd.txt` |

Round 2 复核：两项修复无新增缺陷、无假覆盖，审查方给出 **PASS**。

## 验证记录（Round 2 复审后）

| 命令 | 退出码 | 结果 |
|---|---|---|
| `mvn -o -pl browser4-coding test -Dtest=CodingAgentShellScriptFileTest,CodingAgentShellCommandLimitTest -Dkotlin.compiler.daemon=false` | 0 | 11 个用例：10 过、1 跳过（`.cmd` 在非 Windows 的拒绝分支，当前 Windows 主机跳过） |
| `mvn -o -pl browser4-agentic -am test -Dtest=CodingToolExecutorTest,CodingToolExecutorScriptTest,CodingToolMatrixCoverageTest,CodingToolEffectsCoverageTest -Dkotlin.compiler.daemon=false` | 0 | 92 个用例，0 失败；`CodingToolExecutorScriptTest` 5/5、Matrix 2/2、Effects 4/4 |
| `cargo test --offline --bin browser4-cli commands::tests::test_code_shell` | 0 | 3 个用例全过 |

> 说明：中途一次 `-pl browser4-coding,browser4-agentic` 联合构建触发 Kotlin daemon
> `Connection reset`（机器恢复后 daemon 状态异常），通过 `-Dkotlin.compiler.daemon=false`
> 复跑通过；两次 `clean` 全量构建均为 `BUILD SUCCESS`。验证日志为临时产物，未入库。

## Round 3：转义/编码复查修复（E1/E3/E4/E8）

针对“落盘 → 执行”的转义/编码专项复查，本轮只修 4 项（E2/E5/E6/E7 明确不在范围）：

| # | 严重级 | 缺陷 | 修复 | 测试 |
|---|---|---|---|---|
| E1 | MAJOR | Windows 默认 `.cmd` + 非 ASCII 由 cmd.exe 按 OEM 代码页解码，静默损坏 | `executeFile` 在解释器程序名为 `cmd`/`cmd.exe` 且字节含 >0x7F 时执行前拒绝；提示 ASCII-only 或 `scriptPath="…/job.py"` + `interpreter="python"`（不指向依赖 E2 的 `.ps1` 无 BOM 路径） | `CodingAgentShellScriptFileTest.nonAsciiBatchScriptIsRefused`、`CodingToolExecutorScriptTest.nonAsciiBatchScriptIsRefused`（Windows） |
| E3 | MINOR | POSIX sh/bash 收到 CRLF 后 `\r` 进入 token | `CodingToolExecutor.posixShellNeedsLf` 在写前把 `\r\n` 归一为 `\n`；`executeFile` 对直接传入的残留 `\r` 显式报错 | `CodingToolExecutorScriptTest.crlfIsNormalizedForPosixShell`（POSIX）、`CodingAgentShellScriptFileTest.crlfShellScriptIsRefusedOnPosix`（POSIX） |
| E4 | MINOR | `script` 首字符 U+FEFF 导致首行失败 | 写入前 `removePrefix("\uFEFF")` | mock 断言 `writeFile` 收到去 BOM 文本、`CodingToolExecutorScriptTest.leadingBomIsStripped` |
| E8 | MINOR | `command` + `scriptPath`/`interpreter` 被静默忽略 | 非空即抛 `IllegalArgumentException`（“… require 'script' …”） | `CodingToolExecutorTest.testShellScriptOnlyParametersRequireScript` |

**Round 3 复审**：独立只读审查逐项确认四项修复闭合、未新增执行路径或权限 bypass，测试在修复回退时会失败；
平台条件只跳过不适用的平台分支（Windows 非 ASCII / POSIX CRLF），CI 的 Linux 与 Windows 任务分别覆盖。
`ROUND-3 VERDICT: PASS`（0 BLOCKING / 0 MAJOR）。

Round 3 验证：

| 命令 | 退出码 | 结果 |
|---|---|---|
| `mvn -o -pl browser4-coding -am test -Dtest=CodingAgentShellScriptFileTest,CodingAgentShellCommandLimitTest -Dkotlin.compiler.daemon=false` | 0 | 13 run / 0 fail / 2 skipped |
| `mvn -o -pl browser4-agentic -am test -Dtest=CodingToolExecutorTest,CodingToolExecutorScriptTest,CodingToolMatrixCoverageTest,CodingToolEffectsCoverageTest -Dkotlin.compiler.daemon=false` | 0 | 0 fail；script 8 run / 1 skipped，Matrix 2/2，Effects 4/4，executor XML 83 cases / 0 fail |
| `cargo test --offline --bin browser4-cli commands::tests::test_code_shell` | 0 | 3 passed |

## Round 4：真机 e2e（script 路径 / 编码 / `--script-file`）

runtime bundle 原为 4.17.6 而源码是 4.17.7，先重建（首次 Kotlin daemon `Connection reset`，脚本自动
以 in-process 重试）：

| 命令 | 退出码 | 结果 |
|---|---|---|
| `powershell -File browser4-apps/browser4-bundle/build-runtime-bundle.ps1` | 0 | 新 zip 2026-12-12 00:07:12，149 MB |
| `pwsh ./browser4-tests/permission-e2e/run-permission-e2e.ps1 -Tier A -Case A21-script-file-special-paths,A22-script-crlf-posix` | 0 | **A21 PASS (66.7 s)**；**A22 SKIP — needs POSIX** |
| `cargo test --test e2e --offline -- --scenario=test_mock_code_command_family` | 0 | CLI `--script-file` 断言通过 |
| `pwsh -File browser4-tests/permission-e2e/run-permission-e2e.tests.ps1` | 0 | 330 checks passed |

**首次失败（用例问题，已修）**：A21 最初用 `{runDir}` 作为 `coding_mkdir` 路径，真机上返回
`PATH_DENIED`——coding 工具的工作区是
`…/app-data/agent/<date>/<task>/workspace`，不是仓库根，`{runDir}` 在边界外。改为工作区相对的
`.b4scratch/空 格 工作目录` 后 PASS；这也验证了 workspace 边界仍在生效。

**覆盖结论**：

- 空格+中文 `scriptPath` 与 `workingDir`：A21 真机 PASS（落盘、执行、`coding_read` 逐行读回、
  `coding_stat` 找到中文脚本）。
- LF-only `.cmd`：A21 的脚本用 `\n` 换行，两行都执行（`lf.txt`、`second.txt`），cmd 未截断。
- **POSIX CRLF `.sh`：本机是 Windows，未真机验证**，A22 按 `needs: ["posix"]` 记 SKIP；该行为由
  `CodingToolExecutorScriptTest.crlfIsNormalizedForPosixShell` 在 Linux CI 覆盖。
- `--script-file`：Rust e2e 验证 CLI 读文件→`script`、`scriptPath`/`interpreter` 映射、CLI-only
  `scriptFile` 不外泄、不发送空 `command`；真实执行侧由 A21 的同一 `coding_shell` 路径覆盖。

## Round 5：E2 / E5 / E6 / E7 修复与复审

| 项 | 修复 | 位置 |
|---|---|---|
| E2 | 由 PowerShell 执行的 `.ps1` 写入 UTF-8 BOM（显式非 PowerShell 解释器不加；扩展名先按 FR-19 归一） | `CodingToolExecutor.needsPowerShellBom` / `programNameOf` / `scriptExtension` |
| E5 | 未加引号且首段为含空格程序路径时返回带引号示例的错误，不再按空白分词后报“未知命令” | `CodingAgentShell.unquotedInterpreterPathProblem` |
| E6 | Windows 下 `scriptPath`（解析后的绝对路径）含 `%` 时执行前拒绝 | `CodingAgentShell.executeFile` |
| E7 | 扩展名推断前 `trimEnd(' ', '.')` | `CodingAgentShell.interpreterPrefixFor` / `CodingToolExecutor.scriptExtension` |

**自审要点**：E2 与 E4 组合后恰好一个 BOM（先剥后加）；E5 只在首段是“不存在的路径”时触发，
`pwsh -NoProfile -File`、`/usr/bin/env python`、已加引号路径均放行；E6 只拦 Windows、POSIX
的 `%` 仍合法；E7 对 `.sh`（前导点）无副作用。

**验证**：

| 命令 | 退出码 | 结果 |
|---|---|---|
| `mvn -o -pl browser4-coding ... -Dtest=CodingAgentShellScriptFileTest,CodingAgentShellCommandLimitTest test` | 0 | 含 E5/E6/E7 新用例；POSIX 分支跳过 |
| `mvn -o -pl browser4-coding ... -DskipTests install` | 0 | 供 agentic 使用新 jar |
| `mvn -o -pl browser4-agentic ... -Dtest=CodingToolExecutorTest,CodingToolExecutorScriptTest,CodingToolMatrixCoverageTest,CodingToolEffectsCoverageTest test` | 0 | **100 run / 0 fail / 1 skipped**；`.ps1` 中文 BOM 真机用例通过；E5/E6/E7 通过；跳过项为 POSIX CRLF |
| `cargo test --offline --bin browser4-cli commands::tests::test_code_shell` | 0 | 3 passed |
| `pwsh .../build-runtime-bundle.ps1` | — | 生成 142.3 MB zip；`javap` 确认 `lib/` 内 agentic/coding jar 含 `needsPowerShellBom` / `unquotedInterpreterPathProblem`；脚本在 zip 完成后的清理阶段卡住，核实产物后终止 wrapper |
| `pwsh ./browser4-tests/permission-e2e/run-permission-e2e.ps1 -Tier A -Case A21-script-file-special-paths,A22-script-crlf-posix` | 0 | **A21 PASS (7.7 s)**（新 bundle 真机）；**A22 SKIP — needs POSIX**（Windows 本机未运行，行为由 Linux CI 单测覆盖） |

**ROUND-5 VERDICT: PASS**（0 BLOCKING / 0 MAJOR；E2/E5/E6/E7 均有失败路径测试）。

## 未纳入本次实现（与 spec Non-Goals 一致）

- 脚本正文不逐行重校验：等价于 `coding.write` + 运行文件，权限/边界靠写文件与执行两道门。
- P1 `isCommandOnPath` 缓存、P2 `CODING_SHELL_FREEFORM` 形状提示、P3 文档 warning：仅完成评估
  建议的“落盘执行 + 执行前形状门”，其余保持后续项。
- `.ps1` 默认使用 `pwsh -NoProfile -File`；只有 Windows PowerShell 5.1 的环境需显式传
  `interpreter="powershell -NoProfile -ExecutionPolicy Bypass -File"`（文档已说明可用
  `interpreter` 覆盖）。
