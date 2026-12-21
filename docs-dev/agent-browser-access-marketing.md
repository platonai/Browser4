# 让 AI Agent 像真人一样使用浏览器

## Browser4 · 浏览器接入全景能力

---

想象一下：你给 AI 布置一个任务——"去帮我查一下这封邮件的订单状态"。理想的体验应该是怎样的？

不是 Agent 默默启动一个没人看的无头浏览器跑完就结束，也不是突然弹出一个陌生窗口抢占你的屏幕。

**更好的方式是：Agent 直接坐在你正在用的那个浏览器旁边，轻敲键盘、移动鼠标，和你平时操作没区别。**

这正是 Browser4 的浏览器接入体系在解决的问题。

---

## 一条命令，三种路径

Browser4 提供三种连接方式，覆盖从"完全隐身"到"用户在旁监督"的所有场景——而选择哪一条路径，由任务性质自动决定。

### 🧩 Extension 中继：最自然的方式

```
browser4-cli attach --extension
```

在你的 Chrome 里装一个 Browser4 Extension，Agent 就能直接接管这个浏览器。

**为什么这是首选？** 因为它绕过了 Chrome 不允许默认 Profile 开启远程调试的限制。Agent 看到的就是你日常用的那个浏览器——所有登录态、cookie、地理位置都直接复用，不需要额外启动一个"干净"浏览器再登录一遍。

对于需要访问已登录页面的任务（邮箱、后台管理、社交媒体），这是唯一能零干扰复用用户状态的方式。

### 🔌 CDP 附加：最透明的方式

```
browser4-cli attach --cdp chrome
```

如果你的浏览器已经开了 `--remote-debugging-port`，Agent 可以通过 Chrome DevTools Protocol 直接接入。这种方式比 Extension 更稳定，但有个前提——Chrome 不允许在默认 Profile 上开 debug port，所以你得单独起一个带 `--user-data-dir` 的实例。

适合脚本化场景，或者附加到已经在云端运行的浏览器实例。

### 🚀 自建隔离：最干净的方式

```
browser4-cli open --headed --channel chrome
browser4-cli open --headless --channel chrome   # 后台静默运行
```

当任务不需要用户的登录态时（比如公开页面的数据抓取），Agent 可以让 Browser4 启动一个全新的浏览器——隔离的 Profile、独立的进程，不会污染用户数据。

加上 `--headless` 就是完全隐身的后台运行，用户全程感知不到。

---

## 七种浏览器，按需选用

Browser4 内置对七种浏览器的支持，涵盖 Chromium 衍生系、自研内核和专用指纹浏览器：

| 浏览器 | 场景 | 典型用法 |
|--------|------|---------|
| **Chrome / Edge** | 通用首选 | 默认选择，生态兼容最广 |
| **Brave** | 隐私场景 | 用户本来就在用，直接 attach |
| **Ego Lite** | 反检测、多账号 | 自带指纹隔离，stealth 注入已禁用避免冲突 |
| **Lightpanda** | 轻量无头爬虫 | 非 Chromium 内核，资源占用更低 |
| **Moli Engine** | Rust 生态集成 | 支持 Lexmount，适合服务端场景 |
| **Obscura** | 高强度反检测 | 内建 stealth，不需要 Browser4 额外注入 |

**新增浏览器不需要改代码**——在配置文件里声明一下 channel 名称、内核类型和二进制路径，就能直接用。Browser4 用 SPI 机制隔离了浏览器专属逻辑，核心工厂只看一个字段：`isChromiumBased`。

---

## 反检测：从策略注入到专用浏览器

Agent 行为会被网站识别出来吗？Browser4 提供两层保护：

**第一层：策略注入。** 对于 Chromium 和 Lightpanda、Moli 这类允许注入的浏览器，Browser4 会在启动时注入 stealth.js，抹平 `navigator.webdriver`、补齐缺失的 Chrome 对象、模拟真实的渲染管线特征。

**第二层：专用浏览器。** 对于反检测要求更高的场景，直接使用 Ego Lite 或 Obscura——这类浏览器自带完善的指纹隔离和 Canvas/WebGL 随机化，Browser4 会自动关闭对它们的 stealth 注入，避免双层冲突。

选择哪层，由 resolver 的 `stealthInjectable` 字段声明，Agent 不需要关心。

---

## Display Mode：可见度三档

```
# 用户可见窗口，适合调试
browser4-cli open --headed

# 完全隐身，后台运行（默认）
browser4-cli open --headless

# 高风险操作，每步需用户确认
browser4-cli open --supervised
```

默认配置是 HEADLESS——Agent 跑任务时不会打扰用户。当需要调试或用户在旁监督时，切到 GUI 或 SUPERVISED 即可。

---

## 决策速查

不知道选哪个？按这个思路走就行：

**1. 需要用户的登录态？**
   → 装 Extension ，`attach --extension` 搞定。没有比这更自然的方式了。

**2. 不需要登录态？**
   → 数据抓取用 `open --headless`，反检测场景加 `--channel ego-lite`，追求资源占用低试 `--channel lightpanda`。

**3. 用户在旁边盯着？**
   → 加 `--headed` 让窗口可见，高风险操作加 `--supervised` 每步确认。

---

Browser4 相信，好的 AI Agent 不应该抢用户的屏幕，也不应该偷偷在后台跑另一个浏览器。它应该在你正在用的那个浏览器里，像一个虚拟助手一样，高效、安静、有分寸地完成任务。

这就是 Browser4 的浏览器接入体系——三种路径，七种浏览器，一个原则：**最小干扰用户**。
