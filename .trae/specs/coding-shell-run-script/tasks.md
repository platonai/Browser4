# coding.shell 一次调用写文件 + 执行脚本 — Tasks

依据：`spec.md`。按顺序执行，完成后勾选。

## T1 — `CodingAgentShell.executeFile`（browser4-coding）

- [x] 新增 `executeFile(scriptPath, interpreter = null, timeoutSeconds, workingDir = null)`
  - 执行前：`isExecutionAllowed()`、空白路径、工作区边界、受保护目录、存在性、普通文件、凭证位置
  - 解释器解析：`interpreter` > 扩展名映射 > 平台壳；`.bat/.cmd` 在非 Windows 显式报错
  - 解释器前缀走 `validateCommand` + `operatorScopeViolation`，复用 `commandRefusal` 文案
  - 组合命令 = 解释器前缀 + 引号包裹的绝对路径；调用既有 `runCommand`
  - 复用 `resolveWorkingDir`、`results`、`formatResult` 与异常处理
- [x] 提取/复用 session 计数与超时约束（`MAX_TIMEOUT_SECONDS`）
- [x] 新增形状门 `commandShapeViolation(command)`，在 `execute` / `executeRaw` 的空白检查之后、
  策略校验之前调用
  - Windows：长度 > 7_500 或含换行 → 拒绝，文案含“没有执行任何内容”和 `script=` 提示
  - POSIX：长度 > 100_000 → 拒绝
  - 只作用于执行路径，`isAllowed` / `explain` 不变

验证：`mvn -q -pl browser4-coding -DskipTests compile`

## T2 — `CodingToolExecutor` 参数与分支（browser4-agentic）

- [x] `toolSpec["shell"]` 增加 `script` / `scriptPath` / `interpreter` 及描述
- [x] `"shell"` 分支：
  - `validateArgs` 的 allowed 更新，required 置空后手动校验
  - `command` 空白视为未提供；`command` 与 `script` 互斥；二者都缺失 → `IllegalArgumentException`
  - `script` 空白 → `IllegalArgumentException`
  - 默认 `scriptPath = .b4scratch/shell-<millis>-<seq>.<sh|cmd>`
  - `fs.writeFile(path, script)`；非 `✓` 开头直接返回
  - `shell.executeFile(path, interpreter, timeout, workingDir)`
- [x] 保持既有 `command` 路径仍是 `shell.execute(command, timeout, workingDir)`（mock 兼容）

验证：`mvn -q -pl browser4-agentic -DskipTests compile`

## T3 — CLI `code shell` 选项（cli/browser4-cli）

- [x] `commands.rs`：新增 `--script`、`--script-file`、`--script-path`、`--interpreter`
- [x] `tool_params_fn`：仅在非空时写入 `command`；映射新参数；`--script-file` 以
  `scriptFile` 键传到 `handle_code_command`
- [x] `main.rs` `handle_code_command`：`code-shell` 下读取 `scriptFile` 内容到 `script`，
  并移除 CLI-only 键 `scriptFile`
- [x] 单测：`test_code_shell_script_params` / `test_code_shell_command_only`

验证：`cargo test --manifest-path cli/browser4-cli/Cargo.toml --bin browser4-cli commands::tests::test_code_shell`

## T4 — 测试

- [x] `CodingAgentShellScriptFileTest`（browser4-coding）
  - 多行脚本：两个副产物都存在（Windows `.cmd` / POSIX `.sh`）
  - ≥12,000 字符脚本执行成功
  - 缺失 / 工作区外 / 受保护目录 → `Error:`
  - 解释器解析：`.py→python`、`.ps1→pwsh`、未知显式解释器被 tier 拒绝
- [x] `CodingAgentShellCommandLimitTest`
  - 超限命令拒绝且无副产物
  - Windows 多行命令拒绝
  - `isAllowed(超长命令)` 仍为 true
- [x] `CodingToolExecutorTest` 增补
  - `script` → `fs.writeFile` + `shell.executeFile`
  - `command` + `script` → 异常
  - 都缺失 → 异常
  - `writeFile` 失败 → 原样返回且 `executeFile` 零调用
- [x] `CodingToolExecutorScriptTest`（真实 fs + shell + `@TempDir`）
  - 多行 + 默认 `.b4scratch` 路径
  - 显式 `scriptPath` 为交付脚本
  - 写入失败无副产物

验证：
```bash
mvn test -pl browser4-coding -Dtest='CodingAgentShellScriptFileTest,CodingAgentShellCommandLimitTest'
mvn test -pl browser4-agentic -Dtest='CodingToolExecutorTest,CodingToolExecutorScriptTest'
```

## T5 — 文档

- [x] `skills/browser4-coding/SKILL.md`：Shell & Filesystem Tools 增加 `script` 用法与限制
- [x] `skills/browser4-cli/references/shell-quoting.md`：大脚本/多行脚本改为 `script=` 或
  `--script-file`
- [x] `docs-dev/copilot/coding-shell-large-script-evaluation-2026-11-22.md`：追加实现状态
- [x] `cli/browser4-cli/src/commands.rs` 的选项描述即 CLI help（无需改 help.rs）

## T6 — 验证与审查

- [x] `mvn -q -pl browser4-coding,browser4-agentic -DskipTests compile`
- [x] `mvn test -pl browser4-coding -Dtest='CodingAgentShellScriptFileTest,CodingAgentShellCommandLimitTest'`
- [x] `mvn test -pl browser4-agentic -Dtest='CodingToolExecutorTest,CodingToolExecutorScriptTest,CodingToolMatrixCoverageTest,CodingToolEffectsCoverageTest'`
- [x] `cargo test --manifest-path cli/browser4-cli/Cargo.toml --bin browser4-cli commands::tests::test_code_shell`
- [x] `git diff --stat` 核对：无无关改动、无受保护文件
- [x] 提交独立审查（`.trae/specs/coding-shell-run-script/review.md`），按意见修复后复审

## T7 — 转义/编码复查修复（E1/E3/E4/E8）

- [x] E1：`CodingAgentShell.executeFile` 对 Windows `cmd`/`cmd.exe` 执行的非 ASCII 脚本
  显式拒绝（含 ASCII-only / `interpreter="python"` 提示，不指向 `.ps1` 无 BOM 方案）
- [x] E3：`CodingToolExecutor.posixShellNeedsLf` 在 POSIX `sh`/`bash` 目标上把 CRLF 归一为 LF；
  `executeFile` 对残留 `\r` 的 shell 脚本显式报错
- [x] E4：`script.removePrefix("\uFEFF")` 后再写入/执行
- [x] E8：`command` + 非空 `scriptPath`/`interpreter` 抛 `IllegalArgumentException`
- [x] 测试：非 ASCII `.cmd`（Windows）、CRLF `.sh`（POSIX + 拒绝分支）、BOM 首字符、
  多余 `scriptPath`/`interpreter`
- [x] 文档：ToolSpec 描述、`skills/browser4-coding/SKILL.md`、`shell-quoting.md`
- [x] 验证：
  `mvn -o -pl browser4-coding -am test -Dtest=CodingAgentShellScriptFileTest,CodingAgentShellCommandLimitTest`
  → 9 run / 0 fail / 2 skipped；`mvn -o -pl browser4-agentic -am test`
  `-Dtest=CodingToolExecutorTest,CodingToolExecutorScriptTest,CodingToolMatrixCoverageTest,CodingToolEffectsCoverageTest`
  → 0 fail（script 8 run / 1 skipped，Matrix 2/2，Effects 4/4）；cargo 3/3
- [x] Round 3 复审：`.trae/specs/coding-shell-run-script/review.md` 记录，`ROUND-3 VERDICT: PASS`

## T8 — 真机 e2e（script 路径/编码/CLI）

- [x] `permission-e2e/cases.json` 新增 `A21-script-file-special-paths`（空格+中文 `scriptPath`/
  `workingDir`、LF-only `.cmd`、逐行副产物断言）
- [x] 新增 `A22-script-crlf-posix`（POSIX CRLF `.sh`，Windows 上按 `needs: ["posix"]` SKIP）
- [x] runner 支持 `posix` need；README 的 needs 列表与“不覆盖”说明同步
- [x] Rust e2e `test_mock_code_command_family` 覆盖 `--script-file`：内容→`script`、
  `scriptPath`/`interpreter` 映射、CLI-only 键不外泄、不发送空 `command`
- [x] 运行并记录命令、退出码与失败用例：runtime bundle 重建 `exit=0`；
  `run-permission-e2e.ps1 -Tier A -Case A21,A22` `exit=0`（A21 PASS 66.7s，A22 SKIP — needs POSIX）；
  `cargo test --test e2e -- --scenario=test_mock_code_command_family` `exit=0`；
  harness 自测 `exit=0`（330 checks）。首次 A21 因用例使用 `{runDir}`（coding 工作区外）被
  `PATH_DENIED`，改为工作区相对路径后 PASS——用例问题，不是产品缺陷

## T9 — 复查修复（E2/E5/E6/E7）

- [x] E2：`CodingToolExecutor` 在 PowerShell 执行 `.ps1` 时写入 UTF-8 BOM；显式非 PowerShell
  解释器不加 BOM；`pwsh` 7 兼容
- [x] E5：`CodingAgentShell` 拒绝未加引号且程序路径含空格的 `interpreter`，错误含引号示例
- [x] E6：Windows 下 `scriptPath` 含 `%` 在 `executeFile` 执行前拒绝
- [x] E7：扩展名推断前 `trimEnd(' ', '.')`（shell + executor 两侧）
- [x] 测试：`.ps1` BOM（mock + 真实 pwsh + 显式 sh 不加 BOM）、E5 拒绝、E6 拒绝（Windows）、
  E7 `job.ps1.` / POSIX `job.sh `
- [x] 文档：ToolSpec 三个参数描述、`SKILL.md`、`shell-quoting.md`
- [x] 验证：`browser4-coding` 测试 exit 0；`browser4-agentic` 100 run / 0 fail / 1 skipped
  （新增 BOM 与 E5/E6/E7 用例全部通过）；A21 真机 e2e 见 review.md Round 4/5
- [x] Round 5 复审：`review.md` 记录，`ROUND-5 VERDICT: PASS`
