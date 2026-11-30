# 外部智能体浏览器与连接方式选择指南

> 核心原则：**最小干扰用户** —— 能附加就不启动，能复用登录态就不新建 Profile，能隐身就不出现在用户视线里。

## 一、浏览器生态全景

Browser4 通过 SPI 扩展机制支持多浏览器，分为 Chromium 衍生和非 Chromium 自研两大阵营：

| 浏览器 | id | 内核 | stealth 注入 | 启动路径 | 定位 |
|--------|-----|------|-------------|---------|------|
| Google Chrome | `chrome` | Chromium | ✅ 注入 | ChromeLauncher 参数拼接 | 主力，兼容性最广 |
| Microsoft Edge | `msedge` | Chromium | ✅ 注入 | ChromeLauncher 参数拼接 | Windows 生态首选 |
| Brave | `brave` | Chromium | ✅ 注入 | ChromeLauncher 参数拼接 | 隐私用户首选 |
| Ego Lite | `ego-lite` | Chromium | ❌ 禁注入 | ChromeLauncher 参数拼接 | 指纹浏览器，自带反检测 |
| Lightpanda | `lightpanda` | 自研（非 Chromium） | ✅ 注入 | 端口分配→进程拉起→CDP 连接 | 轻量 Rust 无头浏览器 |
| Moli Engine | `moli` | 自研（非 Chromium） | ✅ 注入 | 端口分配→进程拉起→CDP 连接 | Rust 无头浏览器，支持 Lexmount |
| Obscura | `obscura` | 自研（非 Chromium） | ❌ 禁注入 | 端口分配→进程拉起→CDP 连接 | 反检测浏览器，内建 stealth |

**扩展新浏览器** 无需改代码：在 `application.properties` 中添加 `browser.channel.<name>.engine.type = chromium | native` 等配置块即可启用。

### 关键 resolver 特性代码位置

- 浏览器解析器接口：`browser4-core/browser4-protocol/.../BrowserBinaryResolver.kt`
- 注册表与发现逻辑：`browser4-core/browser4-protocol/.../BrowserBinaryResolverRegistry.kt`（三级合并：配置 → ServiceLoader → 内建兜底）
- 启动工厂分流逻辑：`browser4-core/browser4-protocol/.../DefaultBrowserFactory.kt`
- 各浏览器实现：独立 `browser4-browser-*` jar，通过 ServiceLoader 发现

---

## 二、连接方式三维矩阵

### 维度 1：附加 vs 自建

这是"最小干扰用户"的第一决策点：

| 模式 | 命令 | 浏览器谁启动 | Profile 来源 | 对用户的干扰 | 适用场景 |
|------|------|-------------|-------------|-------------|---------|
| **附加（attach）** | `attach --extension` 或 `attach --cdp` | 用户自己的浏览器 | 用户日常 Profile | 零新增窗口，复用登录态 | 日常网页任务、需要已登录状态 |
| **自建（open）** | `open --headed --channel chrome` | Browser4 启动独立进程 | 隔离的临时 Profile | 新增浏览器窗口/进程 | 需要干净环境、避免污染用户数据 |

附加模式下，session 携带 `browser.launch.policy=attached`，永远不会自行启动浏览器。附加失败时明确报错并提示重新 attach，而不是偷偷启动一个新浏览器（丢失登录态）。

**关键代码：** `AbstractPulsarSession.createBoundDriver()` 中检查 `attached` 策略，阻止替换启动。

### 维度 2：传输层（CDP vs Extension）

附加模式下的两种 CDP 通道：

| 特性 | `attach --extension` | `attach --cdp` |
|------|---------------------|----------------|
| 复用日常登录态 | ✅ 是（默认 Profile） | ❌ 否（独立 Profile） |
| 需要用户提前操作 | 安装 Browser4 Extension + 一键批准 | 用 `--remote-debugging-port=N` 重启浏览器 |
| 支持 Chrome 默认 Profile | ✅ Extension 不受此限 | ❌ Chrome 拒绝在默认 Profile 开 debug port |
| 支持的浏览器 | Chrome / Edge 全系 | Chrome / Edge / Ego Lite / 任意支持 CDP |
| ego-lite 支持 | ❌ 不支持 | ✅ 支持 |
| 会话保活 | 扩展 WebSocket 中继，`chrome://` 内部页可能断连 | 稳定，纯 TCP 连接 |
| 自动批准 | `BROWSER4_EXTENSION_TOKEN` 跳过确认 | 无（port 本身就是授权） |

> **核心洞察：** Chrome 拒绝在默认 Profile 上开启 `--remote-debugging-port`。所以 `attach --cdp` 本质上是附加到独立 Profile 的浏览器，并不能复用用户日常登录态。**`attach --extension` 是唯一能复用日常 Chrome 登录态的方式**。

### 维度 3：Display Mode

| 模式 | 行为 | 适用场景 |
|------|------|---------|
| HEADLESS | 无窗口，后台运行 | 纯数据抓取、爬虫、后台任务 |
| GUI | 有窗口，用户可见 | 需要观察执行过程、调试 |
| SUPERVISED | 有窗口，高风险操作需用户确认 | 高风险操作、用户在旁监督 |

默认值由 `browser.display.mode` 配置（出厂 HEADLESS），session 级参数优先（`open --headed` 覆盖为 GUI）。

---

## 三、Profile 模式四象限

自建浏览器（`open`）的四种 Profile 模式：

| 模式 | 命令 | Profile 隔离度 | 用途 |
|------|------|--------------|------|
| SYSTEM_DEFAULT | `open --profile system-default` | 🔴 完全不隔离，用系统默认 Profile | 必须用用户已登录状态，但不想走 attach |
| DEFAULT | 默认（无参数） | 🟡 隔离，专用 Browser4 目录 | 日常自动化，Browser4 自有 cookie/登录态 |
| PROTOTYPE | `open --profile prototype` | 🟡 隔离 + 原型环境 | 调试用，有额外 debug 标记 |
| TEMPORARY | `open --profile temporary` | 🟢 完全临时，用完删除 | 一次性任务，不留痕迹 |

---

## 四、决策树

```
任务开始
  │
  ├─ Q1: 是否需要用户的登录态？
  │     │
  │     ├─ YES → Q2: 用户浏览器上是否装了 Browser4 Extension？
  │     │         │
  │     │         ├─ YES → ✅ attach --extension   ← 最优解
  │     │         │
  │     │         └─ NO → Q3: 用户能否用 --remote-debugging-port 重启浏览器？
  │     │                   │
  │     │                   ├─ 能 → attach --cdp chrome (需独立 user-data-dir)
  │     │                   │
  │     │                   └─ 不能 → open --headed --channel chrome --profile system-default
  │     │
  │     └─ NO → Q4: 任务是否需要隐身（反检测）？
  │               │
  │               ├─ YES → Q5: 需要多账号隔离还是单账号？
  │               │         │
  │               │         ├─ 多账号/指纹隔离 → open --channel ego-lite
  │               │         │                   (stealthInjectable=false, ego-lite 自带反检测)
  │               │         │
  │               │         └─ 单账号/轻量 → open --channel chrome --profile temporary --headless
  │               │                        (stealthInjectable=true, Browser4 注入 stealth.js)
  │               │
  │               └─ NO → Q6: 任务是否需要用户观察/交互？
  │                         │
  │                         ├─ 需要 → open --headed --channel chrome
  │                         │
  │                         └─ 不需要 → Q7: 是否需要跨平台/资源低？
  │                                   │
  │                                   ├─ 是 → open --channel lightpanda --headless
  │                                   │      (非 Chromium 内核，资源占用更低)
  │                                   │
  │                                   └─ 否 → open --channel chrome --headless
  │
  ── 特殊场景 ──
  
  Q8: 目标浏览器是 ego-lite（指纹浏览器）？
      └─ 必须 attach --cdp ego-lite（--extension 不支持）
         ego-lite 的 CDP 身份字符串是 Chrome/<version>，但 resolver 会按进程命令行严格匹配
  
  Q9: 远程服务器上运行 Browser4？
      └─ CLI: attach --cdp http://remote-host:9222 --endpoint http://browser4-server:18182
         channel 名解析在本地完成，--cdp chrome 不能和非 loopback --endpoint 组合
  
  Q10: 多个任务需要复用同一个预热浏览器（登录态、地理位置）？
       └─ SWARM: submit --bind <sessionId>（绑定已预热的 profile）
          普通 crawler: 同一 session 内多 tab
```

---

## 五、最小干扰原则的核心实现

1. **附加会话永不自建浏览器** — `AbstractPulsarSession.createBoundDriver()` 中检查 `attached` 策略，阻止替换启动
2. **session 默认懒启动** — 创建 session 不启动浏览器，首个需要页面的 tool call 才启动
3. **profile 模式隔离** — resolver 按 channel 路由，避免跨 Profile 污染
4. **Chrome 默认 Profile 上禁止 debug port** — `attach --cdp` 明确提示需要独立 `--user-data-dir`，引导用户使用 `attach --extension`
5. **stealth 注入由 resolver 声明** — 内建反检测的浏览器（ego-lite、obscura）resolver 设 `stealthInjectable=false`，避免双层冲突

---

## 六、速查表：5 种典型任务的最佳选择

| 任务类型 | 浏览器 | 连接方式 | 核心理由 |
|---------|--------|---------|---------|
| **日常网页操作（已登录）** | 用户日常 Chrome | `attach --extension` | 零干扰、复用登录态 |
| **批量数据抓取（反检测）** | Chrome + stealth 注入 或 Ego Lite | `open --headless` / `open --channel ego-lite` | 隔离 profile、反检测 |
| **脚本化爬虫（轻量）** | Lightpanda 或 Moli | `open --channel lightpanda --headless` | 非 Chromium 内核、资源占用低 |
| **多账号管理** | Ego Lite（每个账号独立 fingerprint） | `attach --cdp ego-lite` 或 `open --channel ego-lite` | 指纹浏览器天然隔离多身份 |
| **用户在旁监督操作** | 任意 GUI 浏览器 | `open --headed` 或 `open --supervised` | 用户可视化，高风险步骤需确认 |
