# Browser4 Showcase Cases

> Auto-generated from `showcase-cases.json`

## 目录

- 🌐 [网页浏览与信息获取](#web) — 7 examples
- ✍️ [表单填写与交互操作](#form) — 6 examples
- 📊 [结构化数据提取](#extract) — 7 examples
- 📸 [视觉输出与截图](#visual) — 6 examples
- ⚖️ [多页面对比分析](#compare) — 6 examples
- 💾 [文件操作与浏览器存储](#file) — 7 examples
- 🐝 [Swarm 多浏览器并行](#swarm) — 8 examples
- 🤖 [Agent 智能体 · 多步骤任务](#agent) — 6 examples
- 🔧 [高级技巧 · 开发与调试](#advanced) — 7 examples
- 🗄️ [HTMLSnapshot + X-SQL](#sql) — 5 examples
- 🕷️ [爬虫 · Loop 定时 · Batch 脚本化](#crawl) — 5 examples
- 🖥️ [CLI 精粒度 · 开发与调试](#cli) — 5 examples
- 🌐 [多浏览器策略 · 按任务选引擎](#multibrowser) — 7 examples
- 🎛️ [PowerCSS <code>:expr()</code> — 视觉特征选择器](#powercss) — 7 examples

---

## 🌐 网页浏览与信息获取

**Web browsing & information retrieval**

让代理像人一样打开网页、阅读内容、提炼要点。

Let the agent open pages, read content, and extract key points like a human.

共 **7** 个案例

### 1. 📰 新闻首页快速摘要

*Quick news homepage summary*

- **难度**: 🟢 Easy
- **技术栈**: goto + 读 DOM / goto + read DOM

**描述**: 打开新闻站首页,自动提炼前 N 条标题和要点。

*Open a news homepage and pull out the top N headlines and key points.*

**Prompt**:

```
打开 https://news.ycombinator.com,把首页前 5 条新闻的标题、
作者和分数列出来,用 Markdown 表格展示。
```

---

### 2. 🔍 搜索引擎查询

*Search engine query*

- **难度**: 🟢 Easy
- **技术栈**: fill + type + read

**描述**: 向搜索引擎提交查询,抓取前几条结果的标题和链接。

*Submit a query to a search engine and capture the titles and links of the top results.*

**Prompt**:

```
打开 https://www.bing.com,搜索 "Browser4 自动化",
把前 3 条结果的标题、摘要和链接告诉我。
```

---

### 3. 🦆 多源交叉搜索

*Multi-source cross search*

- **难度**: 🟡 Medium
- **技术栈**: 多标签 + 数据比对 / multiple tabs + data comparison

**描述**: 在多个搜索引擎同时查询,汇总去重,看同一话题在不同来源上的分布。

*Query several search engines at once, merge and dedupe, and see how one topic is covered across sources.*

**Prompt**:

```
分别打开 DuckDuckGo 和 Bing,搜索 "AI agent browser automation",
把两站各前 5 条结果的域名列出来,看看哪些网站两边都有。
```

---

### 4. 🧩 交互细节观察

*Inspect interaction details*

- **难度**: 🟢 Easy
- **技术栈**: 等待 + 精确属性读取 / wait + precise attribute reads

**描述**: 等页面完整渲染,检查 placeholder、悬停文字、隐藏属性等常规爬虫看不到的细节。

*Wait for a full render, then check placeholders, hover text, and hidden attributes that plain crawlers miss.*

**Prompt**:

```
打开 https://gitee.com 首页,等页面完全加载后,
把搜索框的 placeholder 文字、logo 的 alt 属性、
以及顶部导航栏第一个按钮的 aria-label 原样告诉我。
```

---

### 5. 📚 MDN API 文档深度阅读

*Deep read of MDN API docs*

- **难度**: 🟡 Medium
- **技术栈**: scroll + 结构化阅读 + 代码块计数 / scroll + structured reading + code block count

**描述**: 打开 MDN 的长文档页面,自动滚动,提取各章节小标题和关键代码示例。

*Open a long MDN doc page, auto-scroll, and extract section headings plus key code examples.*

**Prompt**:

```
打开 https://developer.mozilla.org/en-US/docs/Web/API/Document,
滚到页面底部,然后把页面里所有 h2、h3 标题列出来,
并为每个 h2 标题写一句话摘要,最后数一下页面里有多少个 <pre> 代码块。
```

---

### 6. 📑 标签页批量管理

*Bulk tab management*

- **难度**: 🟢 Easy
- **技术栈**: tab-list / tab-select / tab-close

**描述**: list 所有 tab、select 切到指定 tab、关闭指定 tab,不影响其他 tab。

*List all tabs, select a given tab, and close a given tab without touching the others.*

**Prompt**:

```
打开 https://news.ycombinator.com,然后用 goto --new-tab 分别打开
https://gitee.com/platon.AI/Browser4 和 https://baike.baidu.com,
用 tab-list 列出全部 tab(应该有 3 个),
select 到第二个 tab,用 page-info 确认当前 URL 是 Browser4 仓库,
最后 tab-close 关掉它,再 list 确认只剩 2 个。
```

---

### 7. 🔄 历史回退与前进

*History back and forward*

- **难度**: 🟡 Medium
- **技术栈**: go-back / go-forward / reload

**描述**: 用 go-back / go-forward 走浏览器历史,reload 强制刷新,配合 wait 等页面稳定。

*Walk browser history with go-back / go-forward, force a reload, and wait for the page to settle.*

**Prompt**:

```
打开 https://news.ycombinator.com,点进第一条新闻的链接,
再点进链接页里的第一个外部链接(如果有的话),
然后连续 go-back 两次,告诉我每次 go-back 后当前的 URL 是什么,
再 go-forward 一次,告诉我现在在哪个页面,
最后 reload 当前页,确认它还是 HN 首页。
```

---

## ✍️ 表单填写与交互操作

**Forms & interactions**

点击、输入、下拉选择、拖拽——所有能在浏览器里手动做的动作,代理都能替你做。

Click, type, select, drag — anything you can do by hand in a browser, the agent can do for you.

共 **6** 个案例

### 1. 📝 搜索框填写与提交

*Fill and submit a search box*

- **难度**: 🟢 Easy
- **技术栈**: fill + keyboard + wait

**描述**: 在表单里输入关键词,回车或点按钮提交,等结果加载。

*Type a keyword into the form, submit with Enter or the button, then wait for the results.*

**Prompt**:

```
打开 https://baike.baidu.com,在搜索框输入 "Browser4",
回车后告诉我第一页共有多少条结果。
```

---

### 2. 📮 SauceDemo 完整登录购物流程

*Full SauceDemo login & checkout flow*

- **难度**: 🟡 Medium
- **技术栈**: 登录 + 多步交互 + 购物车验证 / login + multi-step + cart verification

**描述**: 用标准账号登录 SauceDemo demo 商城,选两件商品,加入购物车,完成结账。

*Log in to SauceDemo with standard credentials, pick two items, add to cart, and complete checkout.*

**Prompt**:

```
打开 https://www.saucedemo.com,
用户名填 standard_user,密码填 secret_sauce,登录。
进入商品列表页后,把前两件商品加入购物车(点 Add to cart),
然后点右上角购物车图标,确认两件商品都在里面,
最后告诉我购物车总共有几件商品、每件的名称和价格。
(不需要真的结账到付款页面)
```

---

### 3. ☕ 电商网站模拟选购

*Simulated shopping flow*

- **难度**: 🟡 Medium
- **技术栈**: 多步交互 + 条件判断 / multi-step interaction + conditionals

**描述**: 浏览商品 → 筛选 → 加入购物车 → 查看购物车状态。

*Browse products → filter → add to cart → check the cart contents.*

**Prompt**:

```
打开 https://demo.opencart.com,在搜索框搜 "phone",
选第一个商品点进去,选颜色(如果有选项的话)加入购物车,
然后点购物车图标,告诉我购物车里有什么。
```

---

### 4. ⌨️ GitHub 富文本编辑器快捷键

*GitHub rich-text editor shortcuts*

- **难度**: 🟡 Medium
- **技术栈**: press + key combo + 富文本编辑器 / press + key combo + rich-text editor

**描述**: 在 GitHub issue 页面用键盘快捷键操作 Markdown 编辑器,模拟真实写 issue 的场景。

*Use keyboard shortcuts on GitHub's Markdown editor like a real issue writer.*

**Prompt**:

```
打开 https://gitee.com/platon.AI/Browser4/issues/new,
等页面加载完,在标题输入框输入 "test: Browser4 快捷键测试",
然后切到正文的 Markdown 编辑器区域,
模拟按 Ctrl+B 加粗、Ctrl+I 斜体、Ctrl+K 插入链接的键盘事件,
最后用 eval 把编辑器里的 document.getSelection() 内容告诉我。
(完成后关闭标签页,不要真的创建 issue)
```

---

### 5. 🛝 拖拽 Slider 控件

*Drag a slider control*

- **难度**: 🔴 Hard
- **技术栈**: drag + mousedown/mousemove/mouseup

**描述**: 找到真实的 range slider,算好位置,drag 从左端点滑到右端点,读最终值。

*Find a real range slider, compute the coordinates, drag from end to end, then read the final value.*

**Prompt**:

```
打开 https://jqueryui.com/slider/ 这个真实的 jQuery UI Slider 演示页,
找到页面里那个 range slider 元素,
用 drag 把滑块从左端拖到最右端,
然后告诉我 slider 的 value 现在是多少(应该是 100)。
```

---

### 6. 👁️ Hover 悬停触发 Bootstrap Tooltip

*Hover to trigger Bootstrap tooltips*

- **难度**: 🟡 Medium
- **技术栈**: hover + wait + 元素属性 / hover + wait + element attributes

**描述**: 在真实的 Bootstrap Tooltip 演示页上把鼠标移到带 tooltip 的按钮上,等 tooltip 出现,读出它的文字。

*On a real Bootstrap tooltip demo page, hover over a tooltip-enabled button, wait for it to appear, then read its text.*

**Prompt**:

```
打开 https://getbootstrap.com/docs/5.0/components/tooltips/,
向下滚到 Tooltip 示例区域,
找到页面里第一个带 data-bs-toggle="tooltip" 的元素(通常是个按钮或链接),
用 hover 悬停上去,等 800ms 让 tooltip 出现,
告诉我 tooltip 的文字内容是什么,以及触发元素的 data-bs-original-title 属性是不是和 tooltip 文字一致。
```

---

## 📊 结构化数据提取

**Structured data extraction**

用 SQL / XPath / CSS 选择器从 DOM 里精准抽数据,直接导出 JSON / CSV。

Pull precise data out of the DOM with SQL / XPath / CSS selectors and export JSON / CSV directly.

共 **7** 个案例

### 1. 🔗 Hacker News 全站链接 JSON 导出

*Export HN links as JSON*

- **难度**: 🟢 Easy
- **技术栈**: HTMLSnapshot + SQL

**描述**: 把 HN 首页上所有 a 标签的 href 和文字一次性导出为 JSON。

*Export the href and text of every anchor on the HN homepage as JSON in one pass.*

**Prompt**:

```
打开 https://news.ycombinator.com,把所有 a 标签的 href 和文字
用 JSON 数组格式导出,每个元素包含 "href" 和 "text" 两个字段,
注意只导出有实际文字内容的链接,去掉导航栏的重复项。
```

---

### 2. 🧮 Hacker News 抓成 CSV

*Scrape Hacker News into CSV*

- **难度**: 🟡 Medium
- **技术栈**: XPath + 文件写入 / XPath + file write

**描述**: 用 XPath 定位标题和作者,写成 CSV 存到本地。

*Locate titles and authors with XPath, then write them to a local CSV.*

**Prompt**:

```
打开 https://news.ycombinator.com,
用 XPath 抓出所有标题的文字、作者、分数,
写成 CSV 文件保存到本地 hn_top.csv,第一行是表头。
```

---

### 3. 📋 GitHub Releases 表格化

*Tabulate GitHub releases*

- **难度**: 🟡 Medium
- **技术栈**: 多层 DOM 遍历 + 聚合 / multi-level DOM traversal + aggregation

**描述**: 从仓库 Releases 页提取版本号、发布时间、downloads 数。

*Extract version numbers, publish dates, and download counts from a repo Releases page.*

**Prompt**:

```
打开 https://gitee.com/platon.AI/Browser4/releases,
提取最近 5 个 release 的版本号、发布日期、以及每个 release 资产里
总共有多少下载量,用 Markdown 表格展示。
```

---

### 4. 🔎 CSS 选择器快速定位

*Fast CSS selector discovery*

- **难度**: 🟢 Easy
- **技术栈**: inspect + selector 发现 / inspect + selector discovery

**描述**: 不知道用什么选择器?让 Browser4 帮你 inspect 出可复用的 CSS 路径。

*Not sure which selector to use? Let Browser4 inspect the page and hand you a reusable CSS path.*

**Prompt**:

```
打开 https://news.ycombinator.com,
帮我找出 "有多个子元素的列表项" 对应的 CSS 选择器,
给出可直接用于 CSS query 的 selector。
```

---

### 5. 🏗️ Wikipedia 复杂表格解析

*Parse Wikipedia complex tables*

- **难度**: 🔴 Hard
- **技术栈**: table 语义理解 + colspan/rowspan / table semantics + colspan/rowspan

**描述**: 解析跨 th/td 的 Wikipedia 复杂统计表,自动处理 colspan/rowspan,导出为规整 CSV。

*Parse a Wikipedia stats table with th/td and colspan/rowspan, exporting it as clean CSV.*

**Prompt**:

```
打开 https://baike.baidu.com/item/财富世界500强,
找到页面里前两个表格(应该是 Fortune Global 500 的统计表),
把每个表格的表头和所有行的数据写成 CSV,
处理好 colspan 和 rowspan 避免数据错位,
最后告诉我总共输出了多少行数据。
```

---

### 6. ♿ a11y 快照结构提取

*Extract structure from a11y snapshots*

- **难度**: 🟢 Easy
- **技术栈**: snapshot + boxes + a11y

**描述**: 对真实新闻站做带 boxes 的 a11y 快照,统计 role 分布和可访问名称。

*Run a boxed a11y snapshot on a real news site, then tally role distributions and accessible names.*

**Prompt**:

```
打开 https://news.ycombinator.com,做一次带 --boxes 的 a11y snapshot,
告诉我页面里有多少个 role="heading" 的元素、它们的 aria-level 分布,
以及前 10 个 role="link" 的 accessible name。
```

---

### 7. 🎯 真实 iframe 内元素定位

*Locate elements inside a real iframe*

- **难度**: 🔴 Hard
- **技术栈**: frames / frame + selector

**描述**: 在 the-internet.herokuapp.com 的 iframe 测试页切到 iframe 里,读取里面的标题和链接。

*Switch into the iframe on the-internet.herokuapp.com's test page and read its headings and links.*

**Prompt**:

```
打开 https://the-internet.herokuapp.com/iframe,
先列出页面里的所有 frames(应该能看到一个 iframe),
切到那个 iframe,读里面 h1 的文字和所有 a 标签的数量,
然后切回主文档,告诉我主文档里 a 标签的数量,
最后对比两边链接数量,说明 iframe 内部的内容和主文档是什么关系。
```

---

## 📸 视觉输出与截图

**Visual output & screenshots**

整页截图、长图裁剪、特定元素高亮、PDF 导出——让结果看得见。

Full-page shots, cropped long images, highlighted elements, PDF export — make results visible.

共 **6** 个案例

### 1. 🖼️ 整页长截图

*Full-page long screenshot*

- **难度**: 🟢 Easy
- **技术栈**: fullPage screenshot

**描述**: 把滚动条拉到底,截一张完整的长图。

*Scroll to the bottom and capture one complete long screenshot.*

**Prompt**:

```
打开 https://news.ycombinator.com,
对首页截一张完整长图,保存到 hn_home.png。
```

---

### 2. 🎯 Wikipedia 首图元素截图

*Screenshot Wikipedia lead image*

- **难度**: 🟢 Easy
- **技术栈**: element screenshot

**描述**: 只截 Wikipedia 页面右侧信息框里的主图,不截整个页面。

*Capture just the lead image from Wikipedia's info box, not the whole page.*

**Prompt**:

```
打开 https://baike.baidu.com/item/浏览器,
找到页面右侧信息框里的那张主图(通常在 <figure> 里),
只截它本身的图片区域,保存到 wiki_browser_lead.png,
最后告诉我这张图的 width × height 是多少像素。
```

---

### 3. 📄 MDN 长文档 PDF 导出

*Export MDN doc to PDF*

- **难度**: 🟢 Easy
- **技术栈**: page.pdf

**描述**: 把 MDN 长文档打印成 PDF,保留排版和分页。

*Print an MDN long doc to PDF while keeping layout and pagination.*

**Prompt**:

```
打开 https://developer.mozilla.org/en-US/docs/Web/API/Element,
滚到页面底部确保所有图片都加载完毕,
然后把页面导出成 PDF,保存到 mdn_element.pdf,
A4 页面,纵向,边距适中。
```

---

### 4. 🔍 高亮 + 截图

*Highlight + screenshot*

- **难度**: 🟡 Medium
- **技术栈**: eval + screenshot

**描述**: 先给匹配的元素加高亮边框,再截图——标注出数据位置。

*Outline the matching elements first, then screenshot — marking where the data lives.*

**Prompt**:

```
打开 https://news.ycombinator.com,
给页面里所有 class 包含 "titleline" 的元素加一个黄色边框,
然后截整页长图保存到 hn_highlighted.png。
```

---

### 5. 🌈 GitHub 配色采样调色板

*Sample GitHub's color palette*

- **难度**: 🟡 Medium
- **技术栈**: eval + computedStyle

**描述**: eval 读 GitHub 的 computed style,生成页面的主要配色,分析 GitHub 的视觉语言。

*Read GitHub's computed styles via eval and derive its main palette to understand the site's visual language.*

**Prompt**:

```
打开 https://gitee.com,
等页面完全加载(包括所有异步请求),
用 eval 读页面 body 的 background-color、h1/h2 的 color、
a 链接的 color、button 的 background-color 和 border-color,
把它们转成十六进制格式,生成一个 5-6 色的调色板,
告诉我 GitHub 首页的主色调是什么颜色系。
```

---

### 6. 🔎 highlight 元素框标 + 截图

*Mark elements with highlight + screenshot*

- **难度**: 🟢 Easy
- **技术栈**: highlight + screenshot

**描述**: 用 highlight 命令给匹配的元素画红色实线框,再截图保留标注。

*Use the highlight command to draw red solid boxes around matches, then screenshot to keep the marks.*

**Prompt**:

```
打开 https://news.ycombinator.com,
找出页面里所有包含 "Comment" 的链接,
用 highlight 给它们加 2px 红色实线边框,
再截整页保存到 hn_comment_links.png。
```

---

## ⚖️ 多页面对比分析

**Page comparison**

同时打开多个页面,并排比较信息,输出差异报告。

Open several pages at once, compare information side by side, and produce a diff report.

共 **6** 个案例

### 1. 🌟 GitHub 仓库 Star / Release 对比

*Compare GitHub stars / releases*

- **难度**: 🟡 Medium
- **技术栈**: 双 tab + 数据比对 / two tabs + data comparison

**描述**: 比较两个相关仓库的最新版本和热度。

*Compare the latest release and popularity of two related repositories.*

**Prompt**:

```
打开 https://gitee.com/platon.AI/Browser4 和 
https://gitee.com/platon.AI/Browser4,
比较两个仓库的最新 release 版本号、发布时间、star 数,
用表格展示。
```

---

### 2. 🔤 搜索结果并排对比

*Side-by-side search results*

- **难度**: 🟡 Medium
- **技术栈**: 两次搜索 + 交叉比对 / two searches + cross comparison

**描述**: 同一个关键词,不同搜索站看结果差异。

*Use the same keyword on different search sites and compare the results.*

**Prompt**:

```
在 GitHub 分别搜索 "Browser4" 和 "Playwright",
比较两个搜索结果列表各前 3 条的 star 数和语言分布,
用表格列出。
```

---

### 3. 📊 页面加载速度对比

*Compare page load speed*

- **难度**: 🟡 Medium
- **技术栈**: eval + performance API

**描述**: 测量不同网站的 LCP、DOM ready、完整加载时间。

*Measure LCP, DOM ready, and full load time across different sites.*

**Prompt**:

```
分别打开 https://news.ycombinator.com 和 https://gitee.com/platon.AI/Browser4,
用 performance API 测每个页面的 domContentLoaded、loadEventEnd、
和资源请求总数,然后对比两站的加载性能。
```

---

### 4. 🌍 百度百科三个技术词条内容结构对比

*Compare three related Baidu Baike entries*

- **难度**: 🔴 Hard
- **技术栈**: 多站点切换 + 跨词条比对 / multi-site switching + cross-entry comparison

**描述**: 打开三个相关但不同的技术词条,对比各自的页面字数、h2 标题数量、首段摘要长度和信息框字段数。

*Open three related but distinct tech entries and compare their page length, h2 count, lead length, and infobox field count.*

**Prompt**:

```
打开 https://baike.baidu.com/item/网页爬虫,
然后分别打开 https://baike.baidu.com/item/浏览器自动化 和
https://baike.baidu.com/item/Playwright,
对比三个词条: 每个页面的总字数、h2 标题数量、
首段摘要长度、以及右侧信息框的字段数量(如果有的话),
最后用表格汇总三者差异,并说明哪个词条结构最完整。
```

---

### 5. 📝 diff-snapshot 两次快照差异

*diff-snapshot between two captures*

- **难度**: 🟡 Medium
- **技术栈**: htmlsnapshot + diff-snapshot

**描述**: 同一页面前后两次快照对比,自动标记新增/删除/变化。

*Compare two snapshots of the same page and flag additions, removals, and changes.*

**Prompt**:

```
打开 https://news.ycombinator.com,做第一次 HTMLSnapshot 存为 s1,
reload 页面后再做一次存为 s2,
用 diff-snapshot s1 s2,
告诉我有哪些链接发生了变化(新增 / 删除 / 文字改了)。
```

---

### 6. 🌐 跨浏览器 channel 对比 GitHub

*Cross-browser channel comparison on GitHub*

- **难度**: 🔴 Hard
- **技术栈**: open --channel + 双会话 / open --channel + two sessions

**描述**: 同一个 GitHub 仓库页面,分别用 Chrome 和 Brave channel 打开,比 UA 和渲染差异。

*Open the same GitHub repo page with Chrome and Brave channels and compare UA strings and rendering.*

**Prompt**:

```
分别用 channel=chrome 和 channel=brave 打开
https://gitee.com/platon.AI/Browser4,
两次都读 document.title、navigator.userAgent、
以及 README 区域第一个 h2 的文字,
最后告诉我两者在 UA 字符串和页面首屏渲染上有没有差异。
```

---

## 💾 文件操作与浏览器存储

**Files & browser storage**

把结果写成 JSON / CSV / Markdown / HTML,或保存 localStorage / cookies 用于下次续跑。

Write results as JSON / CSV / Markdown / HTML, or persist localStorage / cookies to resume next time.

共 **7** 个案例

### 1. 📝 Hacker News 首页转 Markdown

*Save HN homepage as Markdown*

- **难度**: 🟢 Easy
- **技术栈**: read + file write

**描述**: 自动把 HN 首页的新闻列表转成 Markdown 文件落地,保留标题、分数、作者、链接。

*Turn the HN homepage news list into a Markdown file with titles, scores, authors, and links preserved.*

**Prompt**:

```
打开 https://news.ycombinator.com,
提取首页前 10 条新闻,转成 Markdown 格式:
每条包含标题、分数、作者、链接四行信息,
最后写成一个本地文件 hn_digest.md,
文件开头加一行 "# Hacker News 今日精选"。
```

---

### 2. 📥 GitHub 仓库页原始 HTML 下载

*Download raw HTML from GitHub repo*

- **难度**: 🟢 Easy
- **技术栈**: eval + file write

**描述**: 一字不差地把 GitHub 仓库页的 document.documentElement.outerHTML 存下来,用于离线分析或 re-parse。

*Store the outerHTML of a GitHub repo page verbatim for offline analysis or re-parsing.*

**Prompt**:

```
打开 https://gitee.com/platon.AI/Browser4,
等页面完全渲染后,
把 document.documentElement.outerHTML 写到本地 browser4_repo.html 文件,
然后用 Python/Node 之类的工具离线再解析一次,
告诉我两种方式得到的页面里 h1 的内容是否一致。
```

---

### 3. 🧾 GitHub 环境快照写成 JSON

*GitHub environment snapshot as JSON*

- **难度**: 🟡 Medium
- **技术栈**: eval 多字段聚合 / eval multi-field aggregation

**描述**: 记录 GitHub 仓库页的 title、UA、viewport、localStorage 条目、meta 标签等运行时信息。

*Record a GitHub repo page's title, UA, viewport, localStorage entries, and meta tags.*

**Prompt**:

```
打开 https://gitee.com/platon.AI/Browser4,
等页面完全渲染后,用 eval 收集:
  - document.title
  - navigator.userAgent
  - window.innerWidth × window.innerHeight
  - localStorage 全部 key 和 value
  - 页面上所有 <meta> 标签的 name/content
把这些字段写成 JSON 文件 github_env.json 保存到本地。
```

---

### 4. 🍪 Cookies / Storage 导入导出

*Import / export cookies & storage*

- **难度**: 🟡 Medium
- **技术栈**: storage.export / import

**描述**: 把浏览器状态存成 JSON 文件,下次运行直接加载避免重新登录。

*Save browser state to a JSON file and load it next run to skip logging in again.*

**Prompt**:

```
打开 https://gitee.com,
把当前会话的所有 cookies、localStorage、sessionStorage
导出为一个 JSON 文件 github_session.json 保存到本地。
(下次运行时可以加载这个文件恢复登录状态。)
```

---

### 5. 📤 Wikipedia 页面主图批量下载

*Batch download Wikipedia lead images*

- **难度**: 🟡 Medium
- **技术栈**: eval + HTTP download

**描述**: 打开 Wikipedia 多个页面,找到每个页面右侧信息框里的主图,批量下载到本地目录。

*Open several Wikipedia pages, find each page's lead image, and batch-download them to a local directory.*

**Prompt**:

```
打开 https://baike.baidu.com/item/网页爬虫,
找到页面右侧信息框 <figure> 里那张主图的 src,
download 保存到 downloads/wiki_images/web_scraping.jpg,
然后打开 https://baike.baidu.com/item/浏览器 和
https://baike.baidu.com/item/自动化测试,
各自下载信息框主图到 downloads/wiki_images/ 目录,
保持原始文件名或用 slug 命名,最后告诉我下载了哪些文件。
```

---

### 6. 🗃️ GitHub localStorage 精确读写

*Read/write GitHub's localStorage*

- **难度**: 🟡 Medium
- **技术栈**: storage-set / storage-get

**描述**: 在 GitHub 上精细地操作 Web Storage:列 key、设值、刷新验证持久性。

*Operate GitHub's Web Storage precisely: list keys, set values, and verify persistence across reloads.*

**Prompt**:

```
打开 https://gitee.com,
等页面加载完,列出 localStorage 里所有 key(应该能看到一些 GitHub 自己的 key),
设一个 b4_demo = 当前时间戳(比如 Date.now()),
reload 页面后再读一遍 localStorage,
确认 b4_demo 这个 key 还在不在(应该还在,因为是 localStorage),
最后再把这个 key 删掉。
```

---

### 7. 📤 download 批量资源下载到目录

*Download resources into a directory*

- **难度**: 🟡 Medium
- **技术栈**: download + eval

**描述**: 找到页面里的 img src/href 指向的资源,批量下载到指定目录,保持原始文件名。

*Find img/src/href targets, download them in bulk into a directory, keeping original filenames.*

**Prompt**:

```
打开 https://gitee.com/platon.AI/Browser4,
找出 README 区域里所有 <img> 标签的 src(包括相对路径转绝对路径),
download 其中前 3 张到 downloads/browser4_imgs/,
保持原始文件名,最后告诉我下载了哪些文件。
```

---

## 🐝 Swarm 多浏览器并行

**Swarm parallel browsers**

同时启动多个浏览器,各自独立执行任务,结果汇总在一起。常配合代理池轮换 IP 使用。

Launch several browsers at once, each running its own task, with results merged. Often paired with a proxy pool for IP rotation.

共 **8** 个案例

### 1. 🕷️ 多页面并发抓取

*Concurrent multi-page scraping*

- **难度**: 🔴 Hard
- **技术栈**: swarm submit + 汇总 / swarm submit + aggregation

**描述**: 给 Swarm 一个 URL 列表,每个 worker 负责一个页面,全部跑完后集中汇总。

*Give Swarm a URL list, one page per worker, and aggregate everything once they finish.*

**Prompt**:

```
用 Swarm 并发抓取以下 4 个页面,每个 worker 完成后返回
页面标题、第一段文字、以及页面上 href 的数量:
  - https://news.ycombinator.com
  - https://gitee.com/platon.AI/Browser4
  - https://baike.baidu.com/item/网页爬虫
  - https://developer.mozilla.org/en-US/docs/Web/API/Document
全部完成后用表格汇总。
```

---

### 2. 🌍 多尺寸响应式布局对比

*Responsive layout comparison across viewports*

- **难度**: 🔴 Hard
- **技术栈**: swarm + viewport 参数 / swarm + viewport parameters

**描述**: 用 Swarm 每个 worker 用不同 viewport 打开同一页面,比布局差异。

*Use Swarm workers with different viewports on the same page to compare responsive layout differences.*

**Prompt**:

```
用 3 个 worker 并行打开 https://news.ycombinator.com,
各自 viewport 大小分别模拟手机(375x667)、平板(768x1024)、
桌面(1440x900),每个 worker 告诉我页面的 <title>、
主导航栏里有多少个链接、页面前 5 条新闻的标题是否都还能看到、
以及 body 的第一个可见 div 是什么。
最后汇总对比三种设备上的布局差异。
```

---

### 3. 📰 多站点首页同时截图

*Homepage screenshots for many sites*

- **难度**: 🔴 Hard
- **技术栈**: swarm + 截图 / swarm + screenshots

**描述**: 一个命令让 Swarm 同时为一组网站截首页图。

*One command has Swarm screenshot the homepages of a whole set of sites.*

**Prompt**:

```
启动 Swarm 同时打开以下页面并各自截首页图保存到 screenshots/:
  - https://news.ycombinator.com  → hn.png
  - https://gitee.com            → gitee.png
  - https://baike.baidu.com     → baike.png
每个 worker 完成后返回截图路径。
```

---

### 4. 🧪 多尺寸矩阵测试

*Multi-size viewport matrix*

- **难度**: 🔴 Hard
- **技术栈**: swarm + viewport

**描述**: Swarm 每个 worker 用不同 viewport,同一个 URL 比布局差异。

*Each Swarm worker uses a different viewport to compare layout differences on one URL.*

**Prompt**:

```
提交一个 Swarm 任务:
  worker 1: viewport 375x667  → 打开 https://news.ycombinator.com 读 width/h1/links
  worker 2: viewport 768x1024 → 同上
  worker 3: viewport 1440x900 → 同上
跑完后汇总三版布局差异,告诉我在哪个 viewport 下 HN 的导航栏开始变化、新闻标题是否都还可见。
```

---

### 5. 📊 swarm 任务状态轮询

*swarm task status polling*

- **难度**: 🔴 Hard
- **技术栈**: swarm submit + 轮询状态 / swarm submit + status polling

**描述**: 提交后立刻查状态,等它 all-done 取结果。

*Check status right after submitting, then fetch the results once all-done.*

**Prompt**:

```
提交一个有 3 个 worker 的 Swarm 任务(各自打开 news.ycombinator.com,读 title),
不等它跑完,立刻查询 swarm task 状态,
等 5 秒再查一次,直到所有 worker 都 done,
最后汇总 3 个结果给我。
```

---

### 6. 🔀 Swarm + 代理池:批量轮换 IP

*Swarm + proxy pool: rotate IPs at scale*

- **难度**: 🔴 Hard
- **技术栈**: 代理池 + TEMPORARY + context 轮换 / proxy pool + TEMPORARY + context rotation

**描述**: 设 <code>proxy.rotation.url</code> 指向代理池轮换端点,用 <code>--profile-mode TEMPORARY</code> 每个 context 自动换 IP。

*Point <code>proxy.rotation.url</code> at your pool rotation endpoint and use <code>--profile-mode TEMPORARY</code> so each context rotates its IP.*

**Prompt**:

```
在 application-private.properties 里配置:
  proxy.rotation.url=https://your-proxy-provider.com/rotation-endpoint
  proxy.pool.size=50
然后启动 Swarm:
  swarm create --profile-mode TEMPORARY --max-browser-contexts 5
  swarm submit --workers 10
每个 worker 打开 https://httpbin.org/ip 并返回 origin,
验证 10 个 worker 是否拿到不同的出口 IP,
如果有重复,把 max-browser-contexts 调高到 10 再试。
```

---

### 7. 🗂️ Swarm + SEQUENTIAL:粘性 IP 场景

*Swarm + SEQUENTIAL: sticky IP*

- **难度**: 🔴 Hard
- **技术栈**: SEQUENTIAL vs TEMPORARY + context 粘性 / SEQUENTIAL vs TEMPORARY + context stickiness

**描述**: 有些任务反而要求一个 worker 在同一 IP 下跑完整个子任务——用 <code>SEQUENTIAL</code> 模式,一个 profile 池多 worker 共享。

*Some tasks need one worker to finish a whole subtask on the same IP — use <code>SEQUENTIAL</code> mode with one profile pool shared by many workers.*

**Prompt**:

```
设好 proxy.rotation.url 代理池,
启动 Swarm 用 SEQUENTIAL 模式:
  swarm create --profile-mode SEQUENTIAL --max-browser-contexts 3
提交 3 个 worker,每个 worker 连续访问 3 个 httpbin.org/ip,
汇总每个 worker 3 次访问的出口 IP:
  - SEQUENTIAL 模式下,同一个 worker 应该始终同一个 IP
  - 不同 worker 之间可能共享同一个 context 所以可能同 IP
对比 TEMPORARY 模式跑同样任务时的 IP 分布差异。
```

---

### 8. 🧠 多浏览器分工调度:一个队列自动派活

*Multi-browser work distribution: one queue, auto-dispatch*

- **难度**: 🔴 Hard
- **技术栈**: swarm 队列自动派单 + 负载均衡 / swarm auto-dispatch + load balancing

**描述**: 把不同类型的任务混在一个队列里提交,调度器按各浏览器的空闲情况自动派单,谁先空出来谁领下一个;内存紧张时还会自动暂停、恢复。

*Mix different job types in one queue and let the scheduler hand each job to whichever browser is free — first to finish takes the next one. It also pauses and resumes automatically under memory pressure.*

**Prompt**:

```
启动 Swarm:2 个浏览器上下文,每个最多开 4 个标签页,
把下面 12 个目标混在同一个队列里提交(不要按类型分组):
  - HN 首页 × 4        → 抓前 5 条标题和分数
  - Wikipedia 不同语言首页 × 4 → 各返回 Featured article 标题
  - httpbin.org/ip × 4 → 记录每次拿到的出口 IP
让调度器"谁先空出来谁领下一个",不要自己指定谁跑哪个;
全部跑完后按"任务类型 × 处理它的浏览器上下文"汇总成一张表,
并说明每个上下文各接了几个任务、总耗时多久、负载是否均衡。
```

---

## 🤖 Agent 智能体 · 多步骤任务

**Agent · multi-step tasks**

自然语言驱动的复杂任务,代理会自己决定要点哪些按钮、填什么表单。

Complex tasks driven by natural language — the agent decides which buttons to click and what to fill in.

共 **6** 个案例

### 1. 🎓 网页调研

*Web research*

- **难度**: 🔴 Hard
- **技术栈**: 多步 + 多源 + 汇总 / multi-step + multi-source + synthesis

**描述**: 给一个主题,让代理自己开多个标签搜信息、整合、给出结论。

*Give it a topic; the agent opens multiple tabs, gathers information, and delivers a conclusion.*

**Prompt**:

```
帮我调研一下 "AI 浏览器自动化" 这个方向,
打开 DuckDuckGo 和 Bing 各搜一次,汇总两个搜索结果前 10 条里都出现了哪些公司/项目,
选出你觉得最值得关注的 5 个,分别用一句话介绍,并附上链接。
```

---

### 2. 📈 竞品对比报告

*Competitor comparison report*

- **难度**: 🔴 Hard
- **技术栈**: 多站点 + 多维度 + 生成 / multi-site + multi-dimension + generation

**描述**: 把两个/多个竞品站爬一遍,自动生成结构化对比表。

*Crawl two or more competitor sites and generate a structured comparison table.*

**Prompt**:

```
帮我对比 Browser4 和 Playwright 两个项目,
各自看 GitHub 仓库的 README、最近 release、open issues 数量,
然后打开各自的官网/docs 首页,
提取一句话定位描述、支持哪些编程语言、以及最近一次 commit 时间,
最后生成一个结构化对比表。
```

---

### 3. 🧠 真实页面健康巡检

*Real page health inspection*

- **难度**: 🟡 Medium
- **技术栈**: 多页 + 健康检查 / multi-page + health checks

**描述**: 定期打开一组真实页面,检查关键元素是否存在、加载是否成功、有没有 4xx/5xx 错误。

*Periodically open real pages and check key elements exist, pages load, and no 4xx/5xx errors occur.*

**Prompt**:

```
巡检以下真实页面,每个页面记录: HTTP 状态、最终 URL、
页面 title 是否存在、h1 是否存在、页面上有多少个可点击的链接、
以及 body 文本长度是否 > 100。
页面列表:
  1. https://news.ycombinator.com
  2. https://gitee.com/platon.AI/Browser4
  3. https://baike.baidu.com/item/网页爬虫
  4. https://developer.mozilla.org/en-US/docs/Web/API/Document
最后生成一份巡检报告,标明哪些页面有问题(比如 title 为空或返回 404)。
```

---

### 4. 🔁 GitHub 登录 + 数据获取流水线

*GitHub login + data retrieval pipeline*

- **难度**: 🔴 Hard
- **技术栈**: 登录 + 数据 + 持久化 / login + data + persistence

**描述**: 先登录(用户给 cookies 或手动登录),再在登录后页面取数据,最后登出。

*Log in (supplied cookies or manual login), pull data from authenticated pages, then log out.*

**Prompt**:

```
打开 https://gitee.com,检查是否已登录,
如果未登录就停住让我手动登录(登录完告诉我一声),
登录后打开 https://gitee.com/platon.AI/Browser4,
提取我自己的 issue 列表里最近 5 条,然后把 cookies 存到
本地 github_session.json 供下次使用。
```

---

### 5. 💬 agent-supervise 插话干预

*agent-supervise interjection*

- **难度**: 🔴 Hard
- **技术栈**: agent-supervise + 手动接管 / agent-supervise + manual takeover

**描述**: agent 跑到一半卡住?supervise 模式手动接管一次,再让它继续。

*Stuck halfway? Take over manually in supervise mode, then let the agent continue.*

**Prompt**:

```
启动 agent-supervise 模式:让 agent 打开 https://gitee.com,
尝试自动登录(会失败,因为需要账号密码),
当 agent 提示让我手动登录时,我登录完按回车,
agent 继续执行:打开 Browser4 仓库,读 README 第一屏。
```

---

### 6. 🧠 agent interrupt / resume

- **难度**: 🔴 Hard
- **技术栈**: agent interrupt / resume

**描述**: 用 supervise 的 interrupt 打断正在跑的任务,换个 prompt 再 resume。

*Use supervise's interrupt to break into a running task, change the prompt, then resume.*

**Prompt**:

```
启动 agent 任务:打开 news.ycombinator.com,
等它开始执行 goto 时,用 interrupt 打断它,
然后改任务为:打开 gitee.com/platon.AI/Browser4,读最近 5 条 release,
resume 让它继续,等它最终完成后告诉我结果。
```

---

## 🔧 高级技巧 · 开发与调试

**Advanced techniques · dev & debug**

eval 注入 JS、对话框处理、iframe 穿透、网络拦截——深入到浏览器底层。

Inject JS with eval, handle dialogs, pierce iframes, intercept network traffic — down into the browser internals.

共 **7** 个案例

### 1. ⚡ 运行自定义 JS 批量改 HN 链接

*Run custom JS on HN links*

- **难度**: 🟡 Medium
- **技术栈**: eval DOM + screenshot

**描述**: 在 HN 页面上下文里执行 JS,给所有外部链接加 target=_blank 和虚线边框。

*Execute JS on HN to add target=_blank and a dashed border to every external link.*

**Prompt**:

```
打开 https://news.ycombinator.com,
在页面上下文里运行这段 JS:
  document.querySelectorAll('a[href^="http"]').forEach(a => {
    a.setAttribute('target', '_blank');
    a.style.borderBottom = '1px dashed #58a6ff';
  });
然后截一张整页长图保存到 hn_links_highlighted.png,
告诉我页面上总共有多少个外部链接被改动了。
```

---

### 2. 💬 真实页面 alert / confirm 对话框处理

*Handle real alert/confirm dialogs*

- **难度**: 🟡 Medium
- **技术栈**: dialog.handle + 真实对话框 / dialog.handle + real dialogs

**描述**: 在专门的测试页上处理 alert、confirm 和 prompt 三种原生对话框。

*Handle real alert, confirm, and prompt dialogs on a dedicated test page.*

**Prompt**:

```
打开 https://the-internet.herokuapp.com/javascript_alerts,
页面上有三个按钮: 点 "Click for JS Alert"、"Click for JS Confirm"、"Click for JS Prompt",
分别用 dialog.handle 处理(accept alert、dismiss confirm、accept prompt 并填入 "Browser4"),
每个处理完读页面下方的 "You clicked:" 结果文字,
最后告诉我三次处理后分别显示了什么。
```

---

### 3. 🖼️ iframe 穿透读取内部文档

*Pierce iframe to read its document*

- **难度**: 🔴 Hard
- **技术栈**: frame switching / frameset

**描述**: 在有真实 iframe 的页面上切换到 iframe 内部,读取它的 document 结构。

*On a page with a real iframe, switch inside it and read its document structure.*

**Prompt**:

```
打开 https://the-internet.herokuapp.com/nested_frames,
这个页面有多层嵌套的 frameset,
先列出页面里所有顶层 frames,
分别切到每个 frame 里读它的 body 文本,
然后再打开 https://the-internet.herokuapp.com/iframe,
切到那个 <iframe> 元素内部,读里面 h1 的文字,
最后告诉我两个页面的 frame 结构差异。
```

---

### 4. 🎯 真实文件上传流程

*Real file upload flow*

- **难度**: 🔴 Hard
- **技术栈**: upload + file path

**描述**: 在 SauceDemo checkout 或专门的 upload 测试页上,找到真实的 input[type=file],上传本地文件。

*Find a real input[type=file] on SauceDemo's checkout or the upload test page, then upload a local file.*

**Prompt**:

```
打开 https://the-internet.herokuapp.com/upload,
这个页面有真实的 file input 和上传按钮,
把项目里任意一个 .md 文件(比如 AGENTS.md 或 README.md)上传进去,
然后点 Upload 按钮,
最后告诉我上传后页面显示的 "File uploaded!" 消息,以及上传的文件名是不是和我选的一致。
```

---

### 5. 🛡️ HN 网络请求拦截 / HAR 导出

*HN network interception / HAR export*

- **难度**: 🔴 Hard
- **技术栈**: network interception

**描述**: 打开 HN,抓这次导航产生的所有请求列表,按 size 排序前 5,导出完整 HAR。

*Open HN, capture all requests from that navigation, sort by size, and export full HAR.*

**Prompt**:

```
打开 https://news.ycombinator.com,
等页面加载完(包括所有 XHR/fetch),
把这次导航产生的所有网络请求列出来(method、URL、status、resourceType、transferSize),
按 transferSize 从大到小排前 5 个,
并把完整的 HAR 导出保存到 hn.har 文件。
```

---

### 6. 🛡️ network-route / unroute 图片拦截

*Intercept and block image requests*

- **难度**: 🟡 Medium
- **技术栈**: network-route / network-requests

**描述**: 拦截 HN 页面上所有 .png 和 .jpg 请求,让它们返回空 204,看看页面变成什么样。

*Block all .png and .jpg requests on HN, force 204 responses, and see what the page becomes.*

**Prompt**:

```
先打开 https://news.ycombinator.com 看一眼(确认有图片加载),
然后回到页面添加一条 network-route:
  拦截所有 URL 以 .png 或 .jpg 结尾的请求,返回 status=204 body="",
reload 页面后列出所有被 route 掉的请求,
截一张新的长图保存到 hn_no_images.png,
最后 unroute 恢复正常加载。
```

---

### 7. ⚙️ HN 首页 CPU profile 导出

*HN homepage CPU profile*

- **难度**: 🔴 Hard
- **技术栈**: profiler-start / profiler-stop

**描述**: 让浏览器对 HN 首页跑一次完整的 Performance Profiler,把 CPU profile 导出,找出 top 3 耗时函数。

*Run a full Performance Profiler pass on HN's homepage and find the top 3 hottest functions.*

**Prompt**:

```
打开 https://news.ycombinator.com,
profiler-start 开始 CPU profile,
在 profile 运行的 10 秒里,模拟浏览行为: 滚几下页面、点一个链接、go-back 回来,
10 秒后 profiler-stop 停止,
把这次 profile 的结果文件路径告诉我,
再把 profiler 输出里 top 3 耗时函数列出来(函数名、耗时百分比)。
```

---

## 🗄️ HTMLSnapshot + X-SQL

**HTMLSnapshot + X-SQL**

把 DOM 当成表,用 SQL 查——Browser4 独有的查询引擎。选器像列名,页面像一行数据。

Treat the DOM as a table and query it with SQL — a query engine unique to Browser4. Selectors act as columns, the page as a row.

共 **5** 个案例

### 1. 📋 全站链接 SELECT

*SELECT all links*

- **难度**: 🟢 Easy
- **技术栈**: htmlsnapshot query + SQL

**描述**: 把页面上所有 a 标签的 href 和文字当成一个 SQL 表,用 SELECT 一把抓。

*Treat the href and text of every anchor as a SQL table and grab them with SELECT.*

**Prompt**:

```
打开 https://news.ycombinator.com,对首页做 HTMLSnapshot,
然后用 SQL 查询:
  SELECT a.href, a.text FROM a
  WHERE a.text IS NOT NULL AND a.text != ''
取前 10 条。
```

---

### 2. 🎯 WHERE 条件过滤

*WHERE filtering*

- **难度**: 🟢 Easy
- **技术栈**: WHERE + LIKE

**描述**: 用 LIKE / REGEXP / IN 精准筛选链接。

*Filter links precisely with LIKE / REGEXP / IN.*

**Prompt**:

```
打开 https://news.ycombinator.com,
用 X-SQL 查询所有指向 gitee.com 的链接:
  SELECT a.href, a.text FROM a
  WHERE a.href LIKE '%gitee.com%'
ORDER BY a.text
把结果列出来。
```

---

### 3. 📊 GROUP BY 域名聚合

*GROUP BY domain aggregation*

- **难度**: 🟡 Medium
- **技术栈**: substring + GROUP BY

**描述**: 把 href 里的域名部分截出来,统计各域名在页面出现多少次。

*Extract the domain from each href and count how often each domain appears on the page.*

**Prompt**:

```
打开 https://news.ycombinator.com,
用 SQL 把 a.href 按域名聚合:
  SELECT substring_index(substring_index(a.href, '/', 3), '//', -1) AS domain,
         COUNT(*) AS cnt
  FROM a
  WHERE a.href LIKE 'http%'
  GROUP BY domain
  ORDER BY cnt DESC
取前 10 行。
```

---

### 4. 🔗 多选择器 UNION 跨 HN 标题和评论链接

*UNION HN titles and comment links*

- **难度**: 🟡 Medium
- **技术栈**: UNION ALL 跨选择器 / UNION ALL across selectors

**描述**: 把 HN 首页的 h2 标题和 "Comment" 链接 UNION 到一张表,拼出一个统一视图。

*UNION HN's h2 titles and Comment links into one unified table.*

**Prompt**:

```
打开 https://news.ycombinator.com,
用 X-SQL 查询页面上所有 h2 标题和所有包含 "Comment" 的链接,
把它们合并成一张 "hn_nodes" 表:
  SELECT 'title' AS node_type, h2.text AS content, NULL AS href FROM h2
  WHERE h2.text IS NOT NULL AND h2.text != ''
  UNION ALL
  SELECT 'comment' AS node_type, a.text AS content, a.href AS href FROM a
  WHERE a.text LIKE '%Comment%'
ORDER BY node_type, content
前 15 条。
```

---

### 5. 🔍 htmlsnapshot grep 正则搜索

*htmlsnapshot grep regex search*

- **难度**: 🟢 Easy
- **技术栈**: snapshot-grep -w -F -v

**描述**: 不写 SQL,直接用正则在快照里 grep 关键信息。

*Skip SQL and grep the snapshot with a regex for the key details.*

**Prompt**:

```
打开 https://news.ycombinator.com,
用 snapshot-grep 搜索页面里所有 "points" 后面带数字的模式,
再用 -w (whole word) 搜索 "Comment" 这个词,
把两处结果分别告诉我。
```

---

## 🕷️ 爬虫 · Loop 定时 · Batch 脚本化

**Crawling · Loop scheduling · Batch scripting**

单个会话太简单?用 Loop 定时巡检出报告,Batch 串成工作流,WebMiner 带 checkpoint 批量跑。

One session too simple? Use Loop for scheduled checks, Batch to chain commands into workflows, WebMiner for checkpointed bulk runs.

共 **5** 个案例

### 1. ⏰ Loop 定时巡检 + 差异报告

*Scheduled Loop check + diff report*

- **难度**: 🔴 Hard
- **技术栈**: loop + diff-snapshot

**描述**: 每隔 15 分钟检查 Hacker News 首页有没有新内容,有变化就把差异列出来。

*Check the Hacker News homepage every 15 minutes and list the differences when something changes.*

**Prompt**:

```
启动一个 loop 任务,每 15 分钟运行一次:
  1) 打开 https://news.ycombinator.com
  2) 做 HTMLSnapshot
  3) 和上一次的快照做 diff-snapshot
  4) 如果有变化,把新增/删除的标题列出来
跑 4 次后停止,把 4 次巡检的汇总报告给我。
```

---

### 2. 📜 Batch 连续操作脚本

*Batch script of chained steps*

- **难度**: 🟡 Medium
- **技术栈**: batch --bail

**描述**: 用 batch 把一串命令串成一个工作流:打开 → 导航 → 快照 → 截图 → 关闭。

*Use batch to chain commands into a workflow: open → navigate → snapshot → screenshot → close.*

**Prompt**:

```
用 batch 顺序执行:
  open --fresh https://news.ycombinator.com
  goto https://gitee.com/platon.AI/Browser4
  snapshot --stdout
  screenshot screenshots/browser4_repo.png
  close
把每一步的结果告诉我,任何一步失败就停(--bail)。
```

---

### 3. ⛏️ WebMiner 爬 Hacker News 评论区

*Mine HN comment sections with WebMiner*

- **难度**: 🔴 Hard
- **技术栈**: webminer / webdb-export

**描述**: 给 HN 首页做种子 URL,让 WebMiner 自动爬前 5 条新闻的评论区,结果落地到目录。

*Seed WebMiner with HN's homepage and let it crawl the comment sections of the top 5 stories.*

**Prompt**:

```
对 https://news.ycombinator.com 跑一次 WebMiner:
  - max-depth = 2
  - max-pages = 15(首页 1 + 5 条新闻链接 + 5 条评论页)
  - output-dir = ./webdb/hn
完成后把抓到的页面数量、每个页面的 title 和主文本摘要列出来,
并说明哪些页面有评论、评论数量大概多少。
```

---

### 4. 🔁 Loop 任务管理(暂停/续跑/停)

*Loop task management (pause/resume/stop)*

- **难度**: 🔴 Hard
- **技术栈**: loop pause/resume/history

**描述**: 一个 loop 任务可以中途 pause 再 resume,历史会被保留,重启不丢。

*A loop task can pause and resume mid-run; history is kept across restarts.*

**Prompt**:

```
启动一个 loop 任务:每 5 分钟打开 https://news.ycombinator.com
取 title 和前 3 条新闻标题摘要,跑 6 次。任务名叫 "hn-titles"。
3 分钟后 pause 它,再 2 分钟后 resume,等它跑完。
最后用 loop history 把 6 次的结果列出来,
并把 loop status 的 JSON 也给我。
```

---

### 5. 🔌 scrape + summarize 组合

*scrape + summarize combo*

- **难度**: 🟡 Medium
- **技术栈**: scrape + summarize

**描述**: scrape 提取主文本,summarize 生成摘要,两个 CLI 命令串起来。

*scrape extracts the main text and summarize condenses it — two CLI commands chained.*

**Prompt**:

```
打开 https://news.ycombinator.com,
用 scrape 提取首页正文,
再用 summarize 生成一句话摘要,
最后把 scrape 的字符数和 summarize 的摘要一起给我。
```

---

## 🖥️ CLI 精粒度 · 开发与调试

**Fine-grained CLI · dev & debug**

不想启动浏览器?attach 到已有的 Chrome。需要 state 续跑?cookie/localstorage 精确读写。

Don't want to launch a browser? Attach to an existing Chrome. Need to resume state? Read and write cookies/localstorage precisely.

共 **5** 个案例

### 1. 🔗 Attach 到现有 Chrome

*Attach to an existing Chrome*

- **难度**: 🟡 Medium
- **技术栈**: attach list → attach --cdp

**描述**: 不想让 Browser4 启动新浏览器?用 CDP endpoint、Chrome 扩展,或本地 remote-debugging 端口直接 attach。

*Do not want Browser4 to launch a browser? Attach via a CDP endpoint, the Chrome extension, or a local remote-debugging port.*

**Prompt**:

```
列出当前能 attach 的浏览器通道。
然后 attach 到列表里的第一个(CDP endpoint),
告诉我它的版本、有多少个 tab、当前活跃的 URL。
```

---

### 2. 🍪 GitHub Cookie 精确读写

*Precise cookie read/write on GitHub*

- **难度**: 🟡 Medium
- **技术栈**: cookie-list / cookie-get / cookie-set

**描述**: 在 GitHub 域名下列出、读取、设置、删除特定 cookie,验证写权限。

*List, read, set, and delete GitHub-specific cookies to verify write access.*

**Prompt**:

```
打开 https://gitee.com,
列出当前 gitee.com 域名下的所有 cookies,
然后找到 name 包含 "sid" 或 "session" 的 cookie(如果有的话),
读出它的 value、domain、expires,
再设一个测试 cookie: b4test=hello,path=/,domain=gitee.com,
刷新页面后再列出一次,确认 b4test 真的被 set 了,
最后把它删掉。
```

---

### 3. 💾 state-save / state-load

- **难度**: 🔴 Hard
- **技术栈**: state-save / state-load

**描述**: 一次会话跑完,把完整浏览器状态存到磁盘,下次直接 load 回来续跑。

*After a session, save the full browser state to disk and load it back next time to continue.*

**Prompt**:

```
打开 https://gitee.com,检查当前是否有登录态。
  - 如果已登录:state-save 到 github_state.json
  - 如果未登录:让我手动登录,等我提示"好了"后 state-save
然后关闭会话。
新的会话里用 state-load github_state.json,
再打开 https://gitee.com,应该还是登录态。验证一下。
```

---

### 4. 📐 HN 响应式 Resize + 可见性验证

*Resize + visibility checks on HN*

- **难度**: 🟢 Easy
- **技术栈**: resize + is-visible + is-enabled

**描述**: 把窗口调到不同尺寸,用 is-visible / is-enabled / wait 验证关键元素状态是否还保持可用。

*Resize the window and verify key elements stay visible/enabled with is-visible / is-enabled / wait.*

**Prompt**:

```
打开 https://news.ycombinator.com,
先在桌面尺寸(1440x900)下:
  - 告诉我页面上有多少个可见的新闻标题(a.titleline)
  - 检查"More"链接是否可见
  - 检查搜索框是否在 viewport 里
然后 resize 到手机尺寸 375x667:
  - 同样三个指标再读一遍
最后 resize 回 1440x900,确认页面恢复正常。
```

---

### 5. 📈 HN Web Vitals 性能采集

*Web Vitals on HN*

- **难度**: 🟡 Medium
- **技术栈**: vitals / web-vitals / eval

**描述**: 在真实新闻站采 Core Web Vitals,用 performance API 读 LCP / FID / CLS / INP。

*Collect Core Web Vitals on a real news site via the performance API: LCP / FID / CLS / INP.*

**Prompt**:

```
打开 https://news.ycombinator.com,
等页面完全加载(包括所有资源),
用 vitals / web-vitals 采集这次导航的 Core Web Vitals,
告诉我 LCP(最大内容绘制)、FID(首次输入延迟)、CLS(累积布局偏移),
以及 performance.now() 从导航开始到现在过了多少毫秒。
```

---

## 🌐 多浏览器策略 · 按任务选引擎

**Multi-browser strategy · pick the engine for the job**

不是每个任务都该用同一个浏览器。发 X 需要用户登录态 → attach 用户的日常 Chrome。小量不登录爬取 → headless 后台静默。大批量无人值守 → LightPanda Rust 原生。先 discover 找可用连接,再按任务属性挑最低扰动的方案。

Not every task deserves the same browser. Posting to X needs user login state → attach their daily Chrome. Small non-logged scrapes → silent headless background. Bulk unattended → LightPanda, Rust-native. Discover available connections first, then pick the lowest-disturbance path the task allows.

共 **7** 个案例

### 1. 📣 X / Twitter 发帖 — attach 用户浏览器

*Post to X — attach the user's daily browser*

- **难度**: 🔴 Hard
- **技术栈**: discover → attach --extension / open --headed + state

**描述**: 发帖、回复、点赞这类操作必须走用户已登录的 profile。attach --extension 零扰动接入,让代理复用用户的日常 Chrome/Edge session。

*Posting, replying, and liking must ride the user's logged-in profile. attach --extension plugs in with zero disturbance and reuses their daily Chrome/Edge session.*

**Prompt**:

```
任务:在 https://x.com 上发一条推,内容是 "Browser4 多浏览器策略测试 🧪"。

第 0 步(必做,零扰动):
  browser4-cli discover
  browser4-cli attach --list
  如果列表里有 X.com 的 cookie → attach --extension(登录态已经在用户日常浏览器里)
  如果列表里没有 → open --headed 让我手动登一次,然后 state save x_login.json

第 1 步:
  browser4-cli -s x goto https://x.com/compose/post
  snapshot,找到发帖 textbox 和 Post 按钮的 ref

第 2 步:
  fill textbox_ref "Browser4 多浏览器策略测试 🧪"
  click post_button_ref
  等 Post 按钮消失

最后:发帖完成,截图 x_posted.png 给我。
```

---

### 2. 🕵️ 后台静默无头浏览器 — 少量公开页面采集

*Silent headless — small public-page scrape*

- **难度**: 🟡 Medium
- **技术栈**: open --headless / -s 命名 session / close / open --headless / -s named sessions / close

**描述**: 不登录、不触发登录墙的公开页面,用默认 HEADLESS 后台启动。零窗口、零告警,跑完即灭。

*Public pages with no login walls run in the default HEADLESS background. No window, no alert, gone when done.*

**Prompt**:

```
任务:在不登录的前提下,抓取 HN 和 Reddit 的今日热门前 5 条标题和分数。

discover 之后确认:
  - 没有需要 attach 的用户浏览器
  - 没有已跑的 Browser4 session

开两个后台无头 session:
  browser4-cli -s hn open --headless https://news.ycombinator.com
  browser4-cli -s reddit open --headless https://www.reddit.com/r/programming/

各自:
  snapshot -v 0
  htmlsnapshot query 'SELECT ...' 抓标题和分数

最后汇总成一张表,关闭两个 session(close,不留残进程)。
```

---

### 3. 🚀 大批量无人值守 — LightPanda Rust 浏览器

*Bulk unattended — LightPanda Rust browser*

- **难度**: 🔴 Hard
- **技术栈**: channel=lightpanda + swarm + proxy pool

**描述**: LightPanda 是 Rust 从零构建的 AI 原生无头浏览器,非 Chromium 内核。启动更快、内存更小、天然适合代理池轮换、obey-robots 合规。大批量 Swarm/WebMiner/crawl 首选 channel=lightpanda。

*LightPanda is a Rust-native AI headless browser — not Chromium. Faster startup, smaller memory, proxy-pool friendly, robots-compliant. The default channel for bulk Swarm/WebMiner/crawl.*

**Prompt**:

```
任务:用 LightPanda 作为 Swarm 的浏览器引擎,并发抓取 HN 评论区前 10 条。

前置配置(application.properties):
  browser.channels=lightpanda
  browser.channel.lightpanda.aliases=lightpanda, lp
  browser.channel.lightpanda.binary.path=${LIGHTPANDA_PATH}  # 或 brew install lightpanda-io/browser/lightpanda

启动 Swarm 指定 channel:
  browser4-cli swarm create \
    --channel lightpanda \
    --profile-mode TEMPORARY \
    --max-browser-contexts 4 \
    --max-tabs-per-browser 8

提交任务(3 类混排,12 个 worker):
  worker 1-4: HN 首页 → 抓前 10 条标题 + 分数
  worker 5-8: httpbin.org/ip → 验证 IP 轮换
  worker 9-12: DuckDuckGo 搜索 → 抓前 5 条结果

LightPanda 优势在本任务中体现在:
  - 每个 TEMPORARY profile 启动 <1s(Chromium 冷启动 ~3-5s)
  - 4 context × 8 tabs = 32 并发,内存 <1GB
  - --obey-robots 默认开启,合规抓取

完成后汇总三批结果,关闭 Swarm 释放资源。
```

---

### 4. 🤝 混合策略:同一任务不同环节选不同浏览器

*Hybrid: pick a different engine per task stage*

- **难度**: 🔴 Hard
- **技术栈**: attach / channel=lightpanda / swarm / state

**描述**: 真实工作流很少只有一种需求。登录态获取、数据采集、结果发布三个环节各走最合适的引擎,流水线串起来。

*Real workflows rarely need only one engine. Login capture, data scraping, and result publishing each ride the fittest engine; chain them as a pipeline.*

**Prompt**:

```
任务:调研某竞品的官方博客 + Twitter 动态 + GitHub release,然后把摘要自动发到 X。

流水线:

Stage 1 — 登录获取(一次性,之后可复用):
  attach --extension(用户日常 Chrome,已经登录了 x.com)
  让代理确认 X 登录态
  state save x_login.json(下次直接 state load,不用再 attach)

Stage 2 — 数据采集(LightPanda 无头并发,不触达任何登录墙):
  open --channel lightpanda https://blog.competitor.com
  WebMiner 爬 2 层,深度到 blog 列表
  htmlsnapshot query 抽标题 + 发布日期 + 首段摘要
  同时 crawler Twitter 搜索公开结果(无头,不登录 Twitter 不触发风控)
  同时 swarm 4 worker 各自打开 gitee.com/platon.AI/Browser4,抓 release notes

Stage 3 — 汇总 + 发布(回到用户浏览器发帖):
  attach --extension 回到用户 Chrome
  open x.com/compose/post
  把三批采集到的数据整合成一条 thread 发出去

全链路零窗口零打扰,只有发帖那步用用户浏览器。
```

---

### 5. 🧪 反爬升级:GUI 有头 + 人工介入一次

*Anti-bot escalation: headed + one human intervention*

- **难度**: 🔴 Hard
- **技术栈**: --headless 失败 → --headed + 人工 → state save → state load + --headless / --headless fail → --headed + human → state save → state load + --headless

**描述**: 无头被打了 → 升级到 --headed 让人类解决 CAPTCHA/Cloudflare,之后 state save 固化登录态,后续任务继续无头。升级一次够用很久。

*Headless blocked → escalate to --headed for a single human CAPTCHA/Cloudflare, state save the login, then subsequent tasks keep running headless. One escalation buys a long tail.*

**Prompt**:

```
任务:抓取 LinkedIn 某公司的 about 页面详情。LinkedIn 对无头探测比较敏感。

第 0 次尝试(默认):
  open --headless https://www.linkedin.com/company/company-name/about/
  snapshot → 页面被 Cloudflare challenge 挡住了,拿到的是 empty shell
  exit code = blocked

第 1 次升级(--headed,给人类一个窗口):
  open --headed https://www.linkedin.com/
  pause("浏览器已经打开,请手动过 CAPTCHA/Cloudflare,登录完回我")
  用户完成 → 代理再 snapshot,应该看到正常 LinkedIn 页面
  state save linkedin_login.json
  close session

后续任务(再次用无头):
  open --headless https://www.linkedin.com/company/company-name/about/
  state load linkedin_login.json  # cookies 在,无头不会被 challenge 挡住
  snapshot → 拿到真实页面结构
  htmlsnapshot query,完成采集

策略:升一次头,省 N 次后续。state 文件比 attach --extension 更干净,不打扰用户日常浏览器。
```

---

### 6. 🖥️ 多 channel 同时:Chrome vs Brave vs LightPanda 渲染差异

*Multi-channel comparison: Chrome vs Brave vs LightPanda*

- **难度**: 🔴 Hard
- **技术栈**: open --channel × N / -s 多 session 并行 / 对比 / open --channel × N / -s parallel sessions / comparison

**描述**: 同一个 URL 多 channel 同时打开,比 UA 字符串、首屏渲染、图片加载成功率。验证你的业务在不同引擎上的表现。

*Open the same URL across channels and compare UA strings, first-paint, and image-load success. Verify your service on multiple engines.*

**Prompt**:

```
任务:让 https://news.ycombinator.com 在 Chrome、Brave、LightPanda 三个 channel 上同时打开,对比渲染差异。

配置 browser.channels 确保 brave 和 lightpanda 可用后:

browser4-cli -s chrome  open --channel chrome  https://news.ycombinator.com
browser4-cli -s brave   open --channel brave   https://news.ycombinator.com
 browser4-cli -s lp      open --channel lightpanda https://news.ycombinator.com

每个 session 采集:
  - document.title
  - navigator.userAgent
  - h1 的 textContent
  - (eval) performance.now() - performance.timing.navigationStart
  - screenshot → chrome.png / brave.png / lp.png

最后汇总一张对比表:
  UA 字符串差异
  首屏加载时间差异
  有没有某个 channel 渲染失败或元素缺失

提示:LightPanda 是非 Chromium 内核,你会在 UA 字符串里看到它自报的 engine 名,这是最容易观察的差异点。
```

---

### 7. 🔌 CDP attach 专用自动化浏览器 — 零窗口零打扰

*CDP attach to a dedicated automation browser*

- **难度**: 🟡 Medium
- **技术栈**: discover → attach --cdp <port>

**描述**: 有人已经为自动化场景单独启动了带 CDP 的 Chrome(profile 是它自己的,auth 干净)。discover 会报告这个端口,attach --cdp 直接接入——零新进程,零新窗口,authorization 干净。

*Someone already launched a dedicated CDP Chrome for automation (profile owns its logins). discover reports the port — attach --cdp plugs straight in: no new process, no new window, clean authorization.*

**Prompt**:

```
场景:你的运维同事在服务器上已经启动了一个专用 Chrome:
  google-chrome --remote-debugging-port=9222 \
    --user-data-dir=/home/b4/automation-profile \
    https://gitee.com

discover 会报告:
  CDP browser at 127.0.0.1:9222, profile=/home/b4/automation-profile, tabs=3

直接 attach,不用 open:
  browser4-cli attach --cdp 9222

attach 之后:
  browser4-cli snapshot -v 0
  browser4-cli goto https://gitee.com/platon.AI/Browser4
  browser4-cli htmlsnapshot query ...

整个过程:
  - 没有新进程
  - 没有新窗口
  - 不碰用户日常浏览器
  - profile 持久,登录态不丢

这是 P7 discover 排在最前面的推荐,优先级高于 open --headless 和 attach --extension。
```

---

## 🎛️ PowerCSS <code>:expr()</code> — 视觉特征选择器

**PowerCSS <code>:expr()</code> — visual feature selectors**

Browser4 独有的扩展:用 width / height / top / left / char / img / a / sibling / dep 等 13 个数值特征在 CSS 里过滤 DOM。页面结构会变,视觉布局不会变。

A Browser4-only extension: filter the DOM in CSS with 13 numeric features such as width / height / top / left / char / img / a / sibling / dep. Page structure changes; the visual layout does not.

共 **7** 个案例

### 1. 🛒 电商主图自动识别

*Auto-detect the main product image*

- **难度**: 🟡 Medium
- **技术栈**: :expr + DOM_FIRST_IMG

**描述**: 用 <code>:expr(width > 400)</code> 直接捞主图,不用猜它的 CSS class。

*Use <code>:expr(width > 400)</code> to grab the hero image without guessing its CSS class.*

**Prompt**:

```
打开 https://www.amazon.com/s?k=wireless+headphones,
用 X-SQL + PowerCSS 找一张主图:
  SELECT DOM_FIRST_IMG(DOM, 'img:expr(width > 400)') AS hero
  FROM DOM_LOAD_AND_SELECT(CURRENT_URL, ':root')
把主图的 src 和 width/height 告诉我。
```

---

### 2. 📐 正文主栏定位(width + left + char)

*Locate the main column (width + left + char)*

- **难度**: 🟡 Medium
- **技术栈**: 多特征 && 组合 / multi-feature && combination

**描述**: 主栏通常宽、靠左、文本多,用三个特征交叉命中。

*The main column is usually wide, left-aligned, and text-heavy — intersect all three features.*

**Prompt**:

```
打开 https://news.ycombinator.com,
找主内容列:
  SELECT DOM_FIRST_TEXT(DOM, 'div:expr(width > 400 && left > 100 && char > 500)')
  FROM DOM_LOAD_AND_SELECT(CURRENT_URL, ':root')
把匹配到的 div 的 width、left、char、DOM_CSS_SELECTOR 列出来。
```

---

### 3. 🔗 HN 导航链接 vs 正文链接区分

*Tell HN nav links from body links*

- **难度**: 🟡 Medium
- **技术栈**: 位置 + sibling 特征 / position + sibling features

**描述**: 导航栏链接一般 left 小、sibling 多——正文新闻标题链接相反。用位置和 sibling 数量区分。

*Nav links usually have a small left and many siblings — body links are the opposite. Use position + sibling count.*

**Prompt**:

```
打开 https://news.ycombinator.com,
分别统计:
  a) 导航链接: a:expr(left < 50 && sibling > 10) 的数量和文字长度分布
  b) 正文新闻标题链接: a:expr(left > 100 && sibling < 5 && char > 10) 的数量和文字长度分布
把两类链接分别列前 5 条,对比它们的 width 和 left 特征差异。
```

---

### 4. 🧹 HN 噪音块过滤(正文提取增强)

*Filter HN noise blocks for better content extraction*

- **难度**: 🟡 Medium
- **技术栈**: img/a 特征 + 噪音过滤 / img/a features + noise filtering

**描述**: 排除 img/a 多但 text 少的 div,只留真正有内容的块(新闻标题、评论等)。

*Drop divs with many img/a but little text, keeping only blocks with real content (story titles, comments, etc.).*

**Prompt**:

```
打开 https://news.ycombinator.com,
过滤掉小 div、纯图片块、导航块:
  SELECT DOM_TEXT(DOM), DOM_WIDTH(DOM), DOM_CHAR(DOM), DOM_IMG(DOM), DOM_A(DOM)
  FROM DOM_LOAD_AND_SELECT(CURRENT_URL,
    'div:expr(width > 200 && height > 30 && char > 100 && img == 0 && a < 5)')
ORDER BY DOM_CHAR(DOM) DESC
取前 5 行,看看是不是刚好对应 5 条新闻条目。
```

---

### 5. 📱 Amazon 搜索页响应式列数检测

*Detect Amazon search column count*

- **难度**: 🔴 Hard
- **技术栈**: width 分布 + left 分组 + 响应式 / width distribution + left grouping + responsive

**描述**: 把 Amazon 搜索页 resize 到桌面尺寸,用 width/height 特征推断当前 viewport 下有几列商品。

*Resize Amazon's search page to desktop and infer product column count from width/height features.*

**Prompt**:

```
打开 https://www.amazon.com/s?k=laptop,resize 到 1440x900,
统计所有可见 div 的 width 分布(用 expr 做条件筛选:
  div:expr(width > 150 && width < 300 && height > 200 && height < 600)
),然后告诉我:
  - 中间 50% 分位数的 width 是多少
  - 如果把页面里所有匹配的 div 按 left 分组,能分成几列(应该是 3-4 列)
再 resize 到 375x667 手机尺寸重复一次,对比列数变化。
```

---

### 6. 🎁 Amazon 商品卡批量识别

*Bulk product card detection on Amazon*

- **难度**: 🔴 Hard
- **技术栈**: img==1 + 多特征组合 + DOM_ALL_* / img==1 + combined features + DOM_ALL_*

**描述**: 商品卡通常:一张图 + 适中文字 + 固定尺寸区间。用组合特征一把抓。

*Product cards usually have one image, moderate text, and a fixed size range — catch them with combined features.*

**Prompt**:

```
打开 https://www.amazon.com/s?k=headphones,resize 到 1440x900,
批量识别商品卡:
  SELECT DOM_ALL_SLIM_HTML(DOM,
    'div:expr(img == 1 && a > 0 && width > 150 && width < 350 && height > 200 && height < 500 && char > 20)')
  FROM DOM_LOAD_AND_SELECT(CURRENT_URL, ':root')
然后告诉我:
  - 匹配到多少张商品卡
  - 前 3 张的 width、height、char、img、a 各是多少
  - 如果匹配不到,说明可能 viewport 太小,resize 到 1440x900 再试一次
```

---

### 7. 🔄 Fallback 链:多选择器依次尝试

*Fallback chain: try selectors in order*

- **难度**: 🔴 Hard
- **技术栈**: Fallback 链 + area 特征 / fallback chain + area features

**描述**: 先试稳定的 CSS class,失败再退化到 :expr() 视觉特征兜底。

*Try stable CSS classes first, then fall back to :expr() visual features.*

**Prompt**:

```
打开 https://www.amazon.com 随便一个商品页(找个你熟悉的产品),
尝试依次取主图:
  1) #landingImage → data-old-hires
  2) #imgTagWrapperId img → src
  3) img:expr(width > 400 && height > 400) → src
  4) img:expr(width * height > 100000) → src
把真正命中的那一行告诉我,
并说明前几行为什么没命中(如果有的话)。
```

---

