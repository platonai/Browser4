# coding.shell 一次调用写文件 + 执行脚本 — Spec

- 状态：draft → implementing
- 依据：[coding-shell-large-script-evaluation-2026-11-22.md](../../../docs-dev/copilot/coding-shell-large-script-evaluation-2026-11-22.md)
- 涉及模块：`browser4-coding`、`browser4-agentic`、`browser4-rest`（透传）、`cli/browser4-cli`、`skills/browser4-coding`

## Overview

让 `coding.shell` 在一次调用里完成“把脚本落盘并执行”：新增可选参数 `script` /
`scriptPath` / `interpreter`。脚本内容经 `CodingAgentFileSystem.writeFile` 落盘（从而进入
mutation 漏斗、受同一套权限/边界/受保护路径约束），再由 `CodingAgentShell` 以**文件**方式
交给解释器执行。命令行里只有解释器 + 文件路径，因而：

- 不再受 Windows `cmd.exe` ≈ 8,191 字符命令串上限与 `CreateProcess` 32,767 字符上限影响；
- 多行脚本整体执行，不会出现 `cmd.exe /c` 只跑第一行却返回 `exit 0` 的 silent-wrong；
- 不再为每一行 inline body 触发 `isCommandOnPath()` 的 PATH 探测（评估中 ≈95 ms/行）。

同时补上内联命令的**形状门**：超长 / Windows 多行 `command` 在真正执行前显式拒绝，并给出
`script=` 的可执行提示，避免“策略放行、执行必败”的本地化 OS 错误与静默成功。

## Goals

- `coding.shell(script=…, scriptPath=…, interpreter=…)` 一次调用完成写文件 + 执行。
- 默认落盘 `.b4scratch/`（scratch，不计入 finish gate 的 `filesChanged`）；显式 `scriptPath`
  可以是工作区内的交付脚本，并照常被 mutation 记录。
- 大脚本（≥12 KB）、多行脚本在 Windows / POSIX 都能完整执行。
- 失败显式：写入失败、脚本缺失、路径越界、受保护目录、解释器不允许、超时都返回可读错误，
  不会静默返回成功。
- `command` 与 `script` 语义互斥且校验明确；原有 `command` 行为向后兼容。

## Non-Goals

- 不逐行重新校验脚本正文。该能力等价于“`coding.write` 落盘 + `coding.shell` 运行文件”，
  风险面与现状一致；解释器与文件路径仍走 tier/凭证/边界校验。
- 不新增 `coding.runScript` 工具（避免新增方法要同步权限矩阵、effects、prompt 与 CLI 命令）。
- 不修改 `runCode`（私有 temp + cwd 在 workspace 外，定位不同）。
- 不改变 `isAllowed` / `explain` 的策略语义：形状门只作用于执行路径。

## Background & Context

- `CodingToolExecutor`（`browser4-agentic/.../tools/builtin/CodingToolExecutor.kt:995-1002`）
  的 `shell` 分支只接受 `command` / `timeoutSeconds` / `workingDir`；
  `AbstractToolExecutor.validateArgs`（`:202-214`）会拒绝多余参数。
- `CodingAgentShell.execute`（`browser4-coding/.../CodingAgentShell.kt:847-893`）把整条
  command 交给 `runCommand`，后者在 Windows 用 `cmd.exe /c`、POSIX 用 `sh -c`（`:2810-2814`），
  无长度门。
- `CodingAgentFileSystem.writeFile`（`:743-774`）返回 `✓ …` / `Error: …`，成功时经
  `recordMutation`（`:595-625`）记录；`.b4scratch/` 等被 `isNonDeliverableMutationPath`
  （`:2830-2837`）判定为非交付物，不进入 `filesChanged`。
- 两条调用入口共用同一 executor：Agent 侧 `AgentToolManager`，MCP/CLI 侧
  `MCPToolController.dispatchToStandaloneCodingTool`（`:1752-1793`），`coding_shell → shell`。
  因此只改 executor 即可同时覆盖两条入口；CLI 另需把 `code shell` 的新选项映射到参数。

## Design Decision

采用**给 `coding.shell` 增加可选参数**，而不是新增 `coding.runScript`：

1. 调用点最少：Agent / MCP / CLI 已收敛到同一个 `shell` 方法，无需新增 alias、权限矩阵条目、
   effects 声明与 prompt 工具名。
2. `command` 与 `script` 是同一能力的两种形态（内联 / 落盘），放在同一工具里能让提示语与
   拒绝提示指向同一个入口。
3. 新增方法会把 `docs`、`CodingToolMatrixCoverageTest`、`CodingToolEffectsCoverageTest`、
   CLI 命令表都扩一遍，收益不抵成本。

## Functional Requirements

- **FR-1**：`coding.shell` 新增可选参数 `script`（脚本正文）、`scriptPath`（落盘位置）、
  `interpreter`（解释器前缀）。参数白名单、`ToolSpec` 与 help 同步更新。
- **FR-2**：`command` 与 `script` 互斥，二者必须提供一个（空白视为未提供）；冲突/缺失抛
  `IllegalArgumentException`，错误信息给出两种正确写法。
- **FR-3**：提供 `script` 时先调用 `CodingAgentFileSystem.writeFile(path, script)`；返回值不以
  `✓` 开头时**直接返回该错误**，绝不继续执行。
- **FR-4**：`scriptPath` 缺省为 `.b4scratch/shell-<millis>-<seq>.<ext>`，`ext` 为 `cmd`
  （Windows）/`sh`（POSIX）。显式 `scriptPath` 沿用 `writeFile` 的工作区边界、受保护路径与
  `readOnly` 校验。
- **FR-5**：`CodingAgentShell.executeFile(scriptPath, interpreter?, timeoutSeconds?, workingDir?)`
  以文件方式执行：命令串只包含解释器前缀 + 引用后的绝对路径，脚本正文永不进入命令行。
- **FR-6**：解释器解析：显式 `interpreter` 优先；否则按扩展名
  `.sh→sh`、`.bash→bash`、`.py→python`、`.js/.mjs/.cjs→node`、
  `.ps1→pwsh -NoProfile -File`、`.bat/.cmd→cmd.exe /c`；其它/无扩展名回退平台壳
  （Windows `cmd.exe /c`，POSIX `sh`）。`.bat/.cmd` 在非 Windows 上显式报错。
- **FR-7**：解释器前缀走与 `command` 相同的 tier / operator scope 校验；脚本路径校验：
  存在、是普通文件、工作区边界（`allowExternalAccess=false` 时）、非受保护目录、非凭证位置。
  任一不满足返回 `Error: …`，不启动进程。
- **FR-8**：超时与 `workingDir` 语义与 `command` 完全一致；结果计入 `results`，
  `shellOutput` / `shellStatus` 可查；结果格式沿用 `formatResult`。
- **FR-9**：执行路径形状门（`execute` / `executeRaw`）：
  - Windows：`command.length > 7_500` 拒绝；POSIX：`> 100_000` 拒绝；
  - Windows：`command` 含 `\n`/`\r` 拒绝（`cmd.exe /c` 只执行第一行）；
  - 拒绝文本明确“没有执行任何内容”，并提示用 `script=` 或 `&` 连接；
  - 只影响执行，不影响 `isAllowed` / `explain`。
- **FR-10**：CLI `code shell` 新增 `--script`、`--script-file`、`--script-path`、
  `--interpreter`；`--script-file` 由客户端读取本地文件内容后写入 `script` 参数。
  `--stdin` 保持现有语义（填充 `command`）。
- **FR-11**：文档更新：`skills/browser4-coding/SKILL.md`（主）、
  `skills/browser4-cli/references/shell-quoting.md`（大脚本落盘指引）、
  评估文档追加“实现状态”。
- **FR-12**（E1）：Windows 上由 `cmd`/`cmd.exe` 执行的脚本（默认 `.cmd`/`.bat`）若含非 ASCII
  字节，`executeFile` 在执行前显式拒绝：cmd.exe 按控制台 OEM 代码页解码批处理，静默损坏正文。
  提示只给本次范围内可行做法（保持 ASCII，或 `scriptPath="…/job.py"` + `interpreter="python"`），
  不指向依赖未修复 E2 的 `.ps1` 无 BOM 路径。
- **FR-13**（E3）：POSIX 上目标解释器为 `sh`/`bash` 时，写入前把 `\r\n` 归一为 `\n`；
  `executeFile` 对残留 `\r` 的 shell 脚本显式报错（直接调用 `executeFile` 的路径）。
- **FR-14**（E4）：写入前去掉 `script` 首字符 U+FEFF（BOM），避免 cmd 的 `'ï»¿@echo'`
  与 sh 的首行失败。
- **FR-15**（E8）：`command` 非空时携带非空 `scriptPath` 或 `interpreter` 抛
  `IllegalArgumentException`（“… require 'script' …” 且不得与 `command` 组合），不再静默忽略。
- **FR-16**（E2）：目标为 `.ps1` 且由 PowerShell 执行时，写入 UTF-8 BOM（Windows PowerShell 5.1
  否则按 ANSI 读中文；`pwsh` 7 接受 BOM）。显式非 PowerShell 解释器（如 `sh` 跑 `.ps1`）不加 BOM。
  扩展名判定忽略尾随空格/点（见 FR-19）。
- **FR-17**（E5）：`interpreter` 前缀的首个程序路径含空格且未加引号时，执行前返回明确错误并给出
  引号示例；`pwsh -NoProfile -File`、`/usr/bin/env python`、已加引号的路径不受影响。
- **FR-18**（E6）：Windows 下 `scriptPath`（含解析后的绝对路径）含 `%` 时执行前拒绝——cmd.exe 在
  双引号内仍展开 `%VAR%`；提示改用 `%` 无关目录或默认 `.b4scratch`。
- **FR-19**（E7）：扩展名推断前去掉尾随空格与点：Windows 忽略 `job.ps1.` 的尾点，POSIX 保留
  `job.sh ` 的尾空格，二者都不得回退到平台壳。

## Non-Functional Requirements

- **NFR-1**：跨平台：Windows / POSIX 都覆盖落盘执行；无解释器时给出明确错误。
- **NFR-2**：不新增高噪声日志；失败返回结构化文本，不吞异常。
- **NFR-3**：不改变现有 `coding.shell(command=…)` 的校验、超时、输出截断与 session 行为。
- **NFR-4**：脚本正文不进入日志/错误回显（只回显路径与解释器）。
- **NFR-5**：新逻辑有单测 + 端到端（真实 fs + shell + 临时工作区）覆盖，含多行、超长、
  失败路径。
- **NFR-6**：不写入受保护文件，不引入新配置项。

## Acceptance Criteria

### AC-1 多行脚本整体执行
- **Given** 一个临时工作区
- **When** `coding.shell(script="<多行脚本>", scriptPath=".b4scratch/job.<ext>")`
- **Then** 每一行都生效（例如写出两个文件），不再只执行第一行
- **Pass Condition** 端到端测试断言两个副产物都存在

### AC-2 超长脚本可执行
- **Given** ≥12,000 字符的脚本
- **When** 通过 `script` 执行
- **Then** 成功（命令串长度与脚本长度无关）
- **Pass Condition** 真实 shell 测试退出码为成功

### AC-3 写入失败不执行
- **Given** `writeFile` 返回错误（越界、只读、受保护等）
- **When** 调用带 `script` 的 `shell`
- **Then** 返回写入错误，`executeFile` 不被调用
- **Pass Condition** mock 测试 `coVerify(exactly = 0)`；端到端测试断言无副产物

### AC-4 参数语义明确
- **Given** `command` + `script` 同时提供 / 二者都缺失 / `script` 为空
- **When** 调用
- **Then** 抛出带修复提示的 `IllegalArgumentException`
- **Pass Condition** 单测断言异常类型与关键文案

### AC-5 内联超长/多行显式拒绝
- **Given** 超过平台上限的 `command`（或 Windows 多行）
- **When** `coding.shell(command=…)`
- **Then** 执行前返回“未执行”错误并提示 `script=`
- **Pass Condition** 平台分支测试；超限时不创建任何文件

### AC-6 脚本路径失败显式
- **Given** 脚本不存在 / 在工作区外 / 位于受保护目录
- **When** `executeFile`
- **Then** 返回 `Error:` 前缀的明确信息，不启动进程
- **Pass Condition** 单测覆盖三种情况

### AC-7 权限与 effects 不漂移
- **Given** 现有权限矩阵与 effects 覆盖测试
- **When** 新增参数后运行
- **Then** `shell` 仍为 `FS_READ|FS_WRITE|FS_EXEC|NET_CONNECT`，全部方法已分类
- **Pass Condition** `CodingToolMatrixCoverageTest`、`CodingToolEffectsCoverageTest` 通过

### AC-8 CLI 映射
- **Given** `code shell --script … --script-path … --interpreter …`
- **When** 生成工具参数
- **Then** `script` / `scriptPath` / `interpreter` 出现在 MCP 参数中，CLI-only 键不外泄
- **Pass Condition** Rust 单测断言参数 JSON

### AC-9 非 ASCII `.cmd` 显式拒绝（E1）
- **Given** Windows，`script` 含中文且目标为 `.cmd`/`.bat`
- **When** `coding.shell(script=…)`
- **Then** 返回含 `non-ASCII` 的 `Error:`，不执行脚本、无副产物
- **Pass Condition** `CodingAgentShellScriptFileTest.nonAsciiBatchScriptIsRefused` +
  `CodingToolExecutorScriptTest.nonAsciiBatchScriptIsRefused`（Windows 分支）

### AC-10 POSIX CRLF 归一（E3）
- **Given** POSIX，`script` 为 CRLF 且目标为 `.sh`
- **When** `coding.shell(script=…)`
- **Then** 落盘文件为 LF，多行全部执行；直接 `executeFile` 一个 CRLF `.sh` 则返回含
  `carriage return` 的 `Error:`
- **Pass Condition** `CodingToolExecutorScriptTest.crlfIsNormalizedForPosixShell` +
  `CodingAgentShellScriptFileTest.crlfShellScriptIsRefusedOnPosix`（POSIX 分支）

### AC-11 BOM 剥离（E4）
- **Given** `script` 以 U+FEFF 开头
- **When** `coding.shell(script=…)`
- **Then** 写入内容不含 BOM，首行正常执行
- **Pass Condition** mock 断言 `writeFile` 收到去 BOM 文本 +
  `CodingToolExecutorScriptTest.leadingBomIsStripped`

### AC-12 多余参数显式拒绝（E8）
- **Given** 非空 `command` + `scriptPath` 或 `interpreter`
- **When** `coding.shell(…)`
- **Then** 抛 `IllegalArgumentException`，`shell.execute` 不被调用
- **Pass Condition** `CodingToolExecutorTest.testShellScriptOnlyParametersRequireScript`

### AC-13 真机 e2e（permission-e2e Tier A + CLI e2e）
- **Given** 一个运行中的 backend
- **When** 执行 `A21-script-file-special-paths`
- **Then** `scriptPath` 与 `workingDir` 含空格/中文时脚本仍落盘并执行，LF-only `.cmd` 的每一行都运行
  （`lf.txt` / `second.txt` 都能读回），`.b4scratch/空 格 脚本.cmd` 可由 `coding_stat` 找到
- **Given** POSIX backend
- **When** 执行 `A22-script-crlf-posix`
- **Then** CRLF `.sh` 被归一后两行都执行（Windows 上该用例 SKIP 并给出原因）
- **Given** CLI 本地脚本文件
- **When** `browser4-cli code shell --script-file <path> --script-path … --interpreter …`
- **Then** mock backend 收到的 `coding_shell` 参数含 `script`（文件内容）、`scriptPath`、`interpreter`，
  不含 CLI-only 的 `scriptFile`，也不含空 `command`
- **Pass Condition** `run-permission-e2e.ps1 -Tier A -Case A21,A22` +
  `cargo test --test e2e -- --scenario=test_mock_code_command_family`

### AC-14 `.ps1` 写 UTF-8 BOM（E2）
- **Given** `scriptPath=".b4scratch/中文.ps1"` 与含中文的 `script`
- **When** `coding.shell(script=…)`（默认 `pwsh -NoProfile -File`）
- **Then** 落盘内容以 `EF BB BF` 开头，脚本成功执行并写出中文；显式 `interpreter="sh"` 时不加 BOM
- **Pass Condition** `CodingToolExecutorTest.testShellPs1ScriptGetsUtf8Bom` /
  `testShellPs1WithNonPowerShellInterpreterGetsNoBom` +
  `CodingToolExecutorScriptTest.ps1GetsUtf8Bom`（真实 pwsh）

### AC-15 未加引号的空格解释器路径（E5）
- **Given** `interpreter="C:\Program Files\Python311\python.exe"`
- **When** `executeFile`
- **Then** 返回 `Error: … quote the program path …`，不执行；`pwsh -NoProfile -File` 仍正常
- **Pass Condition** `CodingAgentShellScriptFileTest.unquotedInterpreterPathIsRefused`

### AC-16 Windows `%` 脚本路径（E6）
- **Given** Windows 工作区中的 `pct%dir/job.cmd`
- **When** `executeFile`
- **Then** 返回 `Error: … contains '%' …`，脚本不执行
- **Pass Condition** `CodingAgentShellScriptFileTest.percentInScriptPathIsRefused`（非 Windows SKIP）

### AC-17 尾随空格/点的扩展名推断（E7）
- **Given** `job.ps1.`（Windows 忽略尾点）或 POSIX 的 `job.sh `
- **When** 推断解释器
- **Then** 仍得到 `pwsh -NoProfile -File` / `sh`，不回退平台壳
- **Pass Condition** `CodingAgentShellScriptFileTest.trailingSpacesAndDotsDoNotChangeTheInterpreter`

## Test Plan

| 层 | 文件 | 覆盖 |
|---|---|---|
| `browser4-coding` | `CodingAgentShellScriptFileTest.kt` | 多行执行、超长脚本、缺失/越界/受保护路径、解释器解析、E5/E6/E7 |
| `browser4-coding` | `CodingAgentShellCommandLimitTest.kt` | 超长拒绝、Windows 多行拒绝、`isAllowed` 不受影响 |
| `browser4-agentic` | `CodingToolExecutorTest.kt` | 参数互斥/缺失、写失败短路、默认/显式路径、executeFile 参数、E2 BOM |
| `browser4-agentic` | `CodingToolExecutorScriptTest.kt` | 真实 fs + shell 端到端（多行 + 超长 + 失败 + `.ps1` 中文 BOM） |
| `browser4-agentic` | `CodingToolMatrixCoverageTest.kt` | 能力矩阵 / spec 覆盖 |
| `browser4-agentic` | `CodingToolEffectsCoverageTest.kt` | 副作用分类覆盖 |
| `cli/browser4-cli` | `commands.rs` 单测 | `code shell` 新选项 → 参数映射 |

验证命令：

```bash
mvn test -pl browser4-coding -Dtest='CodingAgentShellScriptFileTest,CodingAgentShellCommandLimitTest'
mvn test -pl browser4-agentic -Dtest='CodingToolExecutorTest,CodingToolExecutorScriptTest'
cargo test --manifest-path cli/browser4-cli/Cargo.toml --bin browser4-cli commands::tests::test_code_shell
```

## Risks & Mitigations

| 风险 | 缓解 |
|---|---|
| `.b4scratch` 默认路径在并发任务间碰撞 | 文件名含毫秒时间戳 + 进程内自增序号 |
| Windows 上 `.cmd` 嵌套 `cmd.exe /c` 引号问题 | 端到端 Windows 测试实际执行；路径统一加引号 |
| `scriptPath` 指向交付文件被误当成 scratch | 由 `writeFile` 的 mutation 漏斗决定：`.b4scratch/` 才不计入 |
| 形状门误伤合法长命令 | 阈值留余量（7,500 / 100,000），只作用于执行路径，`isAllowed` 不变 |
