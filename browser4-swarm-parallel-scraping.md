# 批量网页采集慢？试试多浏览器上下文并行

你可能遇到过这样的场景：

准备好 100 个商品链接，一条一条提交抓取，眼看着浏览器 Tab 切来切去，半小时过去才跑完三分之一。或者跑了大半天，最后告诉你有几个页面超时了，还得自己翻日志找原因、重新跑。

单浏览器上下文多 Tab 切换，能支撑的并发量是有上限的——Tab 开多了互相抢资源，Profile 共享意味着登录态一挂全挂，一个页面卡住还会拖慢整批任务的节奏。

Browser4 的 **SWARM 并行抓取机制** 就是为这类场景设计的：它把抓取任务分发到多个独立的浏览器上下文里同时跑，每个上下文有自己的 Cookie Jar 和资源配额，互不干扰。从一个上下文跑到两个、四个，吞吐能力跟着线性扩展。

---

## SWARM 是怎么跑起来的

一次完整的 SWARM 任务，用 6 条命令就能走完：

```bash
# 1. 创建 SWARM 会话，指定并行度
browser4-cli swarm create --max-browser-contexts 2 --max-open-tabs 8

# 2. 准备好你的抓取规则（X-SQL 查询）
# query.sql: SELECT DOM_BASE_URI(DOM) AS url, DOM_FIRST_TEXT(DOM, '#title') AS title
#           FROM DOM_LOAD_AND_SELECT(@url, ':root');

# 3. 批量提交
browser4-cli swarm query --sql @query.sql --seed-file ./product-urls.txt --refresh

# 4. 等它跑完（可选，也可以自己轮询）
browser4-cli swarm status <batch-id>

# 5. 拿结果
browser4-cli swarm result <task-id>

# 6. 释放资源
browser4-cli swarm close
```

SWARM 收到批量请求后，会把任务自动分发到多个浏览器上下文里并行执行。你可以把 `--max-browser-contexts` 设成 2、4 或者更多——具体上限取决于你的机器资源，SWARM 会在内存不足时自动暂停，等页面释放后再继续，不会把机器跑挂。

---

## 三个让 SWARM 不靠运气跑的设计

### 不排队卡死：双维度超时保护

批量跑 100 个页面，排队等 Tab 是正常现象——前面 20 个页面每个耗时 1 分钟，后面的就得等 20 分钟。如果 SWARM 只按单个任务的等待时间来判超时，后面的 80 个会被误杀大半。

所以 SWARM 分两种情况判断任务失败：

- **Worker 已接手但挂起**：任务被某个浏览器上下文捡走了，但 120 秒内没有任何进展——这说明页面本身卡住了，标记失败
- **整个管道停了**：如果队列里有任务等了 10 分钟还没人捡，而且所有上下文也都没在干活——这说明整个 SWARM 会话出问题了（浏览器上下文没起来、Session 挂了），才把排队的任务标记失败

大批次任务不再被误杀，挂掉的任务也不会永远卡在"待处理"状态。

### 不会丢进度：重启后怎么处理

SWARM 把每个任务的状态持久化到本地 JSONL 文件。服务重启后：

- 已完成的任务自动恢复，可以继续查结果
- **未完成的任务不会尝试续跑**——因为 Worker 内部的状态（哪些 Tab 在用、哪个 hyperlink 跑到哪一步了）已经丢了，强行续跑只会出脏数据。这些任务会被标记为"重启中断，请重新提交"，而不是假装什么都没发生

### 批次追踪：每一次提交自带 ID

每次 `swarm query` 或 `swarm submit` 都会自动生成一个 batchId，同一批次的所有任务共享这个 ID。这样你可以：

```bash
# 一次性查整批状态
browser4-cli swarm status 9f2c1d84-...

# 只看失败的
browser4-cli swarm list --batch <id> --status failed --json

# 重跑失败的那几个
browser4-cli swarm submit --seed-file failed-urls.txt --wait
```

不用对着一百个任务 UUID 挨个翻日志。

---

## 什么时候用 SWARM，什么时候用别的

Browser4 里有三种并行模式，选哪个取决于你的工作负载：

| 模式 | 并发模型 | 适合什么 |
|------|---------|---------|
| **crawl** | 单浏览器上下文内多 Tab | 顺序式多页抓取，内置链接发现，保持登录态 |
| **loop** | 周期性重复执行 | 定时监控、价格巡检 |
| **swarm** | 多浏览器上下文并行 | 需要高吞吐的批量抓取、多地区 Profile 同时跑 |

简单判断：**当 Tab 数量不够用了，就该上 SWARM**。

---

## 上手试试

SWARM 是 Browser4 运行时的标准组件，不需要额外安装插件就能用。如果你的 Browser4 是从源码构建的，先运行：

```bash
# 构建并启动后端服务
./b4w.ps1 swarm create --display-mode HEADLESS
```

SWARM 会话默认在 HEADLESS 模式下运行——不弹窗口、资源占用低。需要可视化调试时加上 `--display-mode GUI`。

如果你有特定地区或登录态的抓取需求，可以先在普通 Browser4 会话里把 Cookie 预热好，然后让 SWARM 复用那个 Profile：

```bash
# 先预热 Amazon US 的登录态
browser4-cli -s amazon-us open https://www.amazon.com
# 切到 SWARM 用这个 Profile（会自动降为单上下文）
browser4-cli swarm create --session amazon-us
```

---

批量采集这件事，瓶颈从来不是能不能发请求——而是怎么让一堆请求同时跑起来、不互相打架、出了问题能快速定位。SWARM 做的就是把这些麻烦事藏起来，让你只管把 URL 和抓取规则丢进去，等结果出来就行。

文档和示例：`skills/browser4-cli/references/swarm.md`
X-SQL 查询语法参考：`skills/browser4-cli/references/x-sql.md`
