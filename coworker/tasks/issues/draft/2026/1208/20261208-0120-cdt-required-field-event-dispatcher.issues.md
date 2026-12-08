# Issues: 一个缺失的 schema-required 字段既丢事件、又刷满栈（moli 的 `Network.Request.initialPriority`）

> **Source:** 2026-12-07/08 本机实测（Browser4 `4.17.5-SNAPSHOT` + `cdt-kotlin-client 4.8.0` + moli 1.1.28，Amazon/example.com 真实抓取）
> **Date:** 20261208-0120 · **Mode:** dev
> **状态:** **I2-A 已发布**（`platonai/Browser4base` `2a84b0aaa` → **v4.11.36**，release 流水线成功，artifact 已同步到 Maven Central）；**I2-B 待定**（需在 cdt 生成器侧决定 lenient 方案）；本文件保留作 issue 正文/修复说明
> **上游代码基线:** `platonai/Browser4base` @ `dc145cf8c`；`galaxyeye/chrome-devtools-kotlin-client` @ `0202e77`（VERSION `4.8.2-SNAPSHOT`）
> **报告人:** 本会话 agent（在 Browser4 用 moli 跑 swarm 采集时发现）
> **上游定位:** 主 issue → `platonai/Browser4base`（EventDispatcher 容错）；配套变更 → `galaxyeye/chrome-devtools-kotlin-client`（生成器 nullability）
> **产品侧上下文:** platonai/Browser4#664（I2）

---

## 0. 一句话

CDP 事件里**少一个 schema-required 字段**（moli 不发 `Network.Request.initialPriority`）会让 `EventDispatcher` 抛 `ValueInstantiationException`：这个事件对所有 listener 直接丢失，并且**每个事件打一条完整栈**（一次采集 3282 条），把真正的问题埋掉。

| 编号 | 问题 | 归属仓库 | 建议决策 |
|---|---|---|---|
| I2-A | `ValueInstantiationException` 落进 `catch (t: Throwable)` → 每事件一条带栈 WARN；事件本身被丢弃 | `platonai/Browser4base` | ACCEPT（P0） |
| I2-B | 生成器把 schema-required 字段生成为**非空且无默认值**，非 Chromium CDP 实现少发一个字段就完全无法解码 | `galaxyeye/chrome-devtools-kotlin-client` | ACCEPT（设计层，建议加 lenient 选项） |
| I2-C | 被丢弃的事件没有计数/指标，唯一信号是栈 | `platonai/Browser4base` | ACCEPT（P2） |

---

## 1. 环境与证据

| 项 | 值 |
|---|---|
| Browser4 | `4.17.5-SNAPSHOT`（runtime bundle，Windows 11，JDK 25） |
| CDP client | `ai.platon.cdt:cdt-kotlin-client:4.8.0`（Browser4 根 pom 的 `cdt-kotlin-client.version`） |
| Base 库 | `platonai/Browser4base` @ `dc145cf8c` |
| 引擎 | moli 1.1.28（Rust，原生 CDP，非 Chromium） |
| 日志 | `<bundle>/logs/pulsar.log` |

生产日志里的形态（时间戳来自一次 Amazon 采集）：

```
22:16:25.753 [worker-12] WARN  a.p.p.c.p.t.EventDispatcher - Failed to handle event
com.fasterxml.jackson.databind.exc.ValueInstantiationException: Cannot construct instance of
  `ai.platon.cdt.kt.protocol.types.network.Request`, problem: Parameter specified as non-null is null:
  method ai.platon.cdt.kt.protocol.types.network.Request.<init>, parameter initialPriority
    at ai.platon.pulsar.chrome.protocol.transport.EventDispatcher.deserialize(EventDispatcher.kt:166)
    at ai.platon.pulsar.chrome.protocol.transport.EventDispatcher.handleEvent1(EventDispatcher.kt:317)
    at ai.platon.pulsar.chrome.protocol.transport.EventDispatcher.handleEvent0(EventDispatcher.kt:298)
```

出现次数（同一份日志）：

| 场景 | `parameter initialPriority` 条数 |
|---|---|
| 一次 Amazon 采集会话（2 个榜单页 + 2 个商品页） | **3282** |
| 仅 2 个 Amazon 商品页 | **830** |
| 单次 `https://example.com` 加载 | **12** |

日志里所有 `Parameter specified as non-null is null ... parameter X` 的去重结果只有 **`initialPriority`**
一个（moli 只漏这一个字段；见 §5：任意 required 字段缺失都会走同一条路）。

---

## 2. 最小复现（已实测）

不需要浏览器：用 4.8.0 的 jar + 与 `EventDispatcher.OBJECT_MAPPER` 相同的配置即可复现。
完整程序见附件说明（`Repro.java`，本机验证通过）：

```java
ObjectMapper mapper = new ObjectMapper()
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
        .configure(DeserializationFeature.READ_UNKNOWN_ENUM_VALUES_USING_DEFAULT_VALUE, true);

// moli 1.1.28 sends this shape: no "initialPriority"
String json = "{\"url\":\"https://example.com/\",\"method\":\"GET\","
        + "\"headers\":{},\"referrerPolicy\":\"no-referrer\"}";
mapper.readValue(json, ai.platon.cdt.kt.protocol.types.network.Request.class);
```

实测输出（classpath = cdt-kotlin-client-4.8.0 + jackson 2.19.4 + kotlin-stdlib 2.3.21）：

```
--- moli payload (no initialPriority)
FAILED: com.fasterxml.jackson.databind.exc.ValueInstantiationException
MESSAGE: Cannot construct instance of `ai.platon.cdt.kt.protocol.types.network.Request`,
  problem: Parameter specified as non-null is null: method ...Request.<init>, parameter initialPriority
CAUSE: java.lang.NullPointerException: Parameter specified as non-null is null: ... parameter initialPriority

--- Chromium payload (initialPriority=High)
OK: url=https://example.com/ initialPriority=HIGH

--- payload without referrerPolicy
FAILED: ... parameter referrerPolicy
```

最后一段说明这不是"某个字段"的问题：**任意** schema-required 字段缺失都会同样失败。

---

## 3. 根因 A：`EventDispatcher` 把可预期的解码失败当未知故障（Browser4base）

`pulsar-core/pulsar-browser/src/main/kotlin/ai/platon/pulsar/chrome/protocol/transport/EventDispatcher.kt`

```kotlin
// :54-57
val OBJECT_MAPPER = ObjectMapper()
    .setDefaultPropertyInclusion(JsonInclude.Include.NON_NULL)
    .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
    .configure(DeserializationFeature.READ_UNKNOWN_ENUM_VALUES_USING_DEFAULT_VALUE, true)

// :298-306
private suspend fun handleEvent0(params: JsonNode, unmodifiedListeners: Iterable<DevToolsEventListener>) {
    try {
        handleEvent1(params, unmodifiedListeners)
    } catch (e: MismatchedInputException) {
        logger.warn("Mismatched input, Chrome might have upgraded the protocol | {}", e.message)
    } catch (t: Throwable) {
        logger.warn("Failed to handle event", t)          // ← 每事件一条完整栈
    }
}
```

- `ValueInstantiationException` 是 `JsonMappingException` 的子类，但**不是** `MismatchedInputException`，
  所以落到第二个分支；`:315-320` 每个事件只反序列化一次，抛错即整个事件被丢弃——
  **所有 listener 都收不到 `Network.requestWillBeSent`**。
- 后果一：依赖网络事件的状态机（页面就绪、资源跟踪）漏掉该请求；
- 后果二：一次采集 3.3k 条带栈 WARN，把真正的失败（空页、超时、进程泄漏）埋在噪音里。

"协议升级"在这个兜底里是被预期的场景（注释也这么说），但当前只有一个子类被当成预期，
另一个同等常见的子类被当成 bug 打印。

---

## 4. 根因 B：required 字段生成为非空且无默认（chrome-devtools-kotlin-client）

链路（`galaxyeye/chrome-devtools-kotlin-client`，`4.8.2-SNAPSHOT`）：

1. `browser_protocol.json` → `Network.Request.initialPriority` **没有** `"optional": true`
   （同类型的 `urlFragment`/`postData`/`isLinkPreload` 都有）：

   ```json
   { "name": "initialPriority",
     "description": "Priority of the resource request at the time request is sent.",
     "$ref": "ResourcePriority" }
   ```

2. 生成器只在 `optional == true` 时才把类型变可空、加 `= null`：
   - `cdt-kotlin-protocol-builder/.../support/kotlin/KotlinGenerationContext.kt:120-124`
     ```kotlin
     return if (property.optional == java.lang.Boolean.TRUE) {
         resolution.copy(typeName = resolution.typeName.copy(nullable = true))
     } else resolution
     ```
   - `.../KotlinCommandsBuilder.kt:179-183`
     ```kotlin
     if (property.optional == java.lang.Boolean.TRUE) {
         paramBuilder.addAnnotation(context.optionalAnnotation)
         paramBuilder.defaultValue("null")
     }
     ```
3. 生成结果（两份产物都有同样问题）：
   - `cdt-kotlin-client/.../types/network/Request.kt:42-43`
     ```kotlin
     @param:JsonProperty("initialPriority")
     val initialPriority: ResourcePriority,
     ```
   - `cdt-kotlin-client-serialization/.../types/network/Request.kt:43-46`（kotlinx 变体，同样无默认值）

对 Chrome 这是**正确**的：Chrome 永远发这个字段。但本客户端的目标是"驱动任意 CDP 实现"，
而 moli/lightpanda 这类自研引擎会漏掉个别 required 字段。当前结果是"一个字段缺失 → 整个事件
模型不可构造 → 调用方无法选择忽略"。

---

## 5. 建议修复

### A. `EventDispatcher`（主 issue，改动小、立刻止血）

```kotlin
private suspend fun handleEvent0(params: JsonNode, unmodifiedListeners: Iterable<DevToolsEventListener>) {
    try {
        handleEvent1(params, unmodifiedListeners)
    } catch (e: MismatchedInputException) {
        warnRateLimited("Mismatched input, Chrome might have upgraded the protocol", e)
    } catch (e: ValueInstantiationException) {
        // A missing non-null constructor parameter: a CDP implementation omitted a
        // schema-required field. Drop THIS event, keep the stream, warn once per field.
        warnRateLimited("Event dropped: a required field was absent | ${e.message}", e)
    } catch (t: Throwable) {
        logger.warn("Failed to handle event", t)
    }
}
```

要求：

1. **不允许**把这类可预期的解码失败打成整栈——首次 + 每分钟一次（按 `event method + missing field` 限流），
   消息里带上事件名与被丢字段；
2. 事件丢弃仅影响该事件，**不能**影响后续事件或监听器注册；
3. 加一个被丢弃事件计数器（`events.dropped{reason=deserialize, event=...}`），便于观测（I2-C）；
4. 若担心改变默认行为，可加 `cdp.tolerantDecoding`（默认 true），但"一个坏事件不能刷爆日志"应当是默认。

### B. cdt 生成器（配套变更，建议单独 issue）

给生成器加一个 lenient 模式（只在需要驱动非 Chromium 实现时启用），二选一：

- `-Dcdt.nullableRequired=true`：所有 required 参数也生成 `T? = null`（最省事，但广）；
- 或 `protocol-overrides.json`：按 `Domain.Type.field` 显式声明
  `{"Network.Request.initialPriority": {"optional": true}}`（最小、可审计），
  并让 Jackson 与 kotlinx 两套生成器都吃这份覆盖。

验收：lenient 模式下 `Request` 的 `initialPriority` 为 `ResourcePriority? = null`，
§2 的 moli payload 可以直接解码。

> A 与 B 不是二选一：新引擎总会有新的字段差异，A 是运行时兜底，B 是从源头消除可预期的差异。

---

## 6. 验收测试

| 层 | 用例 |
|---|---|
| Browser4base 单测 | 构造 `Network.requestWillBeSent` 但 `request` 缺 `initialPriority`：断言 (a) 无异常逃逸，(b) 只有一条限流告警，(c) 其他 listener/事件照常，(d) dropped 计数 +1 |
| cdt 生成器 | lenient 模式生成 `val initialPriority: ResourcePriority? = null`；对无该字段的 payload 做往返解码 |
| cdt 运行期 | 用 §2 的 moli payload 断言解码成功且 `initialPriority == null` |
| Browser4 集成 | moli 加载一个页面：`pulsar.log` 中该事件 0 条栈；页面就绪状态机仍触发（对比 `Network` 事件计数） |

---

## 7. 影响面

- 任何用本客户端驱动**非 Chromium CDP 实现**的调用方（Browser4 的 moli/lightpanda 通道）都会踩到；
- 当前行为是"事件静默丢失 + 日志风暴"，两个后果都让上层难以判断"到底是引擎不兼容还是页面慢"；
- 与 Browser4#664 的 I4（并发空页）叠加时，3282 条栈会把空页/超时证据淹掉。

---

## 8. 附件与引用

- 复现程序：`Repro.java`（本会话验证；classpath 见 §2 说明）
- Browser4 侧上下文：platonai/Browser4#664
- 关键文件：
  - `platonai/Browser4base`：`pulsar-core/pulsar-browser/.../protocol/transport/EventDispatcher.kt:54-57, 298-306, 315-334`
  - `galaxyeye/chrome-devtools-kotlin-client`：`browser_protocol.json`（Network.Request）、`cdt-kotlin-protocol-builder/.../KotlinGenerationContext.kt:120-124`、`.../KotlinCommandsBuilder.kt:179-183`、生成物 `cdt-kotlin-client/.../network/Request.kt:42-43` 与 `cdt-kotlin-client-serialization/.../network/Request.kt:43-46`

---

## 9. I2-A 修复记录（已落地）

**提交：** `platonai/Browser4base` `2a84b0aaa`（`main`，未 push）
`fix(transport): drop an undecodable CDP event without a stack trace and count every loss`

改动：

| 文件 | 内容 |
|---|---|
| `EventDispatcher.kt` | `handleEvent0(name, params, listeners)` 增加事件名；`catch (JsonMappingException)` → `reportUndecodableEvent()`（丢弃该事件、限流上报、流继续）；`deserialize(clazz)` 改为 debug + rethrow；新增 `droppedEventCount` / `droppedEventStats()` |
| `EventDecodeFailureReporter.kt`（新） | 按 `<event>:<missingField>` 计数（无损）+ 每 key 每 60s 最多一条可上报记录；时钟可注入 |
| `ChromeDevToolsImpl.kt` | 新增 `numDroppedEvents` 指标计数器，每次丢弃都 +1（限流不掩盖丢失） |
| `EventDispatcherDecodeToleranceTest.kt`（新） | 缺字段事件被丢弃且 key 含字段名；丢弃后正常事件仍投递；不同缺失字段各自计数 |
| `EventDecodeFailureReporterTest.kt`（新） | 首次上报/窗口内静默/跨窗口再报/多 key 独立/计数无损 |

验证：`pulsar-browser` 模块 9 个测试全绿（3 新调度器 + 3 新 reporter + 既有 `ProtocolAXTreeTest` 回归）。

**生效路径（已落地）：** `platonai/Browser4base` `2a84b0aaa` → **v4.11.36**（release 流水线 success，artifact 已同步 Maven Central）；
Browser4 已通过 `browser4-base.version` 4.11.34 → 4.11.36 升级（`8ca6a95e07`）并重建 bundle。
实测（moli 1.1.28，两个 Amazon 商品页）：`ValueInstantiationException` **0**（旧：830 / 3282），仅 3 条限流 WARN；
页面数据 1.57 MB / 1.31 MB 正常提取，空页 0。

**遗留（需下一个 base 版本）：**
- 限流器目前是**每 CDP 连接**一份：一次多标签采集会出现多条报告（同连接内被正确静默，实测 #390）；
- `c.i.BasicDevTools.global.dropped_events` 计数器尚未暴露到 `/api/system/status`（只有摘要计数）或
  `/api/doctor/metrics`（来自另一个 registry，58 个 counter 里没有 `BasicDevTools.*`）；
- 非 Chromium 引擎仍使用 `app-data/browser/chrome/...` 作为 profile 路径。

**GitHub 状态评论：** https://github.com/platonai/Browser4/issues/664#issuecomment-7507692293

