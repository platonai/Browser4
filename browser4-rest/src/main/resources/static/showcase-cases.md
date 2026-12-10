# Browser4 Showcase Cases

> Auto-generated from `showcase-cases.json`

## 目录

- 🌐 [网页浏览与信息获取](#web) — 7 examples
- ✍️ [表单填写与交互操作](#form) — 8 examples
- 📊 [结构化数据提取](#extract) — 7 examples
- 🛒 [电商自动化 · 调研 / 采集 / 运营](#ecommerce) — 9 examples
- 📸 [视觉输出与截图](#visual) — 6 examples
- ⚖️ [多页面对比分析](#compare) — 6 examples
- 💾 [文件操作与浏览器存储](#file) — 7 examples
- 🐝 [Swarm 多浏览器并行](#swarm) — 7 examples
- 🤖 [Agent 智能体 · 多步骤任务](#agent) — 6 examples
- 🔧 [高级技巧 · 开发与调试](#advanced) — 7 examples
- 🗄️ [HTMLSnapshot + X-SQL + PowerCSS](#sql) — 6 examples
- 🕷️ [爬虫 · Loop 定时 · Batch 脚本化](#crawl) — 6 examples
- 🖥️ [CLI 精粒度 · 开发与调试](#cli) — 5 examples
- 🌐 [多浏览器策略 · 按任务选引擎](#multibrowser) — 8 examples
- 🎛️ [PowerCSS <code>:expr()</code> — 视觉特征选择器](#powercss) — 7 examples
- 💻 [编程辅助 · 在线 IDE / PR / 文档](#coding) — 8 examples

---

## 🌐 网页浏览与信息获取

*Web browsing & information retrieval*

让代理像人一样打开网页、阅读内容、提炼要点。

*Let the agent open pages, read content, and extract key points like a human.*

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

*English prompt*

```
Open https://news.ycombinator.com and list the title, author, and score of the top 5 stories on the homepage as a Markdown table.
```

---

### 2. 🔍 搜索引擎查询

*Search engine query*

- **难度**: 🟢 Easy
- **技术栈**: fill + type + read / fill + type + read

**描述**: 向搜索引擎提交查询,抓取前几条结果的标题和链接。

*Submit a query to a search engine and capture the titles and links of the top results.*

**Prompt**:

```
打开 https://www.bing.com,搜索 "Browser4 自动化",
把前 3 条结果的标题、摘要和链接告诉我。
```

*English prompt*

```
Open https://www.bing.com, search for "Browser4 automation", and tell me the title, snippet, and link of the top 3 results.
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

*English prompt*

```
Open DuckDuckGo and Bing separately, search for "AI agent browser automation", list the domains of the top 5 results from each site, and see which websites appear on both.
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

*English prompt*

```
Open the https://gitee.com homepage, wait for the page to fully load, then tell me exactly what the search box placeholder text says, the logo's alt attribute, and the aria-label of the first button in the top navigation.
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

*English prompt*

```
Open https://developer.mozilla.org/en-US/docs/Web/API/Document, scroll to the bottom, then list every h2 and h3 heading on the page. Write a one-sentence summary for each h2 heading, and finally count how many <pre> code blocks there are.
```

---

### 6. 📑 标签页批量管理

*Bulk tab management*

- **难度**: 🟢 Easy
- **技术栈**: tab-list / tab-select / tab-close / tab-list / tab-select / tab-close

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

*English prompt*

```
Open https://news.ycombinator.com, then use goto --new-tab to open https://gitee.com/platon.AI/Browser4 and https://baike.baidu.com in new tabs. Use tab-list to list all tabs (there should be 3). Select the second tab, use page-info to confirm the current URL is the Browser4 repo, finally tab-close it and list again to confirm only 2 remain.
```

---

### 7. 🔄 历史回退与前进

*History back and forward*

- **难度**: 🟡 Medium
- **技术栈**: go-back / go-forward / reload / go-back / go-forward / reload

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

*English prompt*

```
Open https://news.ycombinator.com, click through to the first story link, then click the first external link on that linked page (if any). Then go back twice in a row — tell me what the current URL is after each go-back. Go forward once and tell me which page we are on. Finally reload the current page and confirm it is still the HN homepage.
```

---

## ✍️ 表单填写与交互操作

*Forms & interactions*

点击、输入、下拉选择、拖拽——所有能在浏览器里手动做的动作,代理都能替你做。

*Click, type, select, drag — anything you can do by hand in a browser, the agent can do for you.*

共 **8** 个案例

### 1. 📝 搜索框填写与提交

*Fill and submit a search box*

- **难度**: 🟢 Easy
- **技术栈**: fill + keyboard + wait / fill + keyboard + wait

**描述**: 在表单里输入关键词,回车或点按钮提交,等结果加载。

*Type a keyword into the form, submit with Enter or the button, then wait for the results.*

**Prompt**:

```
打开 https://baike.baidu.com,在搜索框输入 "Browser4",
回车后告诉我第一页共有多少条结果。
```

*English prompt*

```
Open https://baike.baidu.com, type "Browser4" into the search box, press Enter, and tell me how many results there are on the first page.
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
登录 SauceDemo 测试商城(账号 standard_user / 密码 secret_sauce),选两件商品加入购物车,查看购物车。

告诉我购物车里有几件商品、每件的名称和价格。不需要真的结账到付款页面。
```

*English prompt*

```
Log into the SauceDemo demo store (username standard_user / password secret_sauce), pick two items and add them to the cart, then view the cart.

Report how many items are in the cart and the name and price of each. No need to proceed to the payment page.
```

---

### 3. 🔐 Quotes to Scrape: 带 CSRF 的登录 + 会话保持 + 登出

*Quotes to Scrape: CSRF login + session keep + logout*

- **难度**: 🟡 Medium
- **技术栈**: CSRF token + fill + submit + wait + 会话保持 / CSRF token + fill + submit + wait + session keep

**描述**: L3 测试站:登录页有 CSRF token,test/test 可登录;登录成功后导航栏从 Login 变 Logout,且出现 Top Ten tags 侧边栏,证明 session cookie 生效。全程用同一个 session 保持状态。

*L3 test site: the login page carries a CSRF token, test/test works. After login the nav switches from Login to Logout and the Top Ten tags sidebar appears — proof the session cookie is active. Use the same session throughout.*

**Prompt**:

```
目标站点: https://quotes.toscrape.com/login (L3 爬虫测试站, 带 CSRF token)。

打开登录页，读取 CSRF token，填写 test/test 提交登录。
验证登录成功（导航栏 Login → Logout，侧边栏出现 Top Ten tags）。

登录态下访问 JS 渲染页 https://quotes.toscrape.com/js/，
采集前 5 条 quote 的 text、author、tags，返回 JSON。
最后点击 Logout 登出，确认会话清理干净。

全程用同一个 session，不要切换 session。
```

*English prompt*

```
Target: https://quotes.toscrape.com/login (L3 scraping test site with CSRF token).

Open the login page, read the CSRF token, fill in test/test, and submit.
Verify login succeeded (nav switches from Login to Logout, Top Ten tags sidebar appears).

While logged in, visit the JS-rendered page https://quotes.toscrape.com/js/ and scrape the first 5 quotes' text, author, and tags as JSON.
Finally click Logout and confirm the session is cleaned up.

Use the same session throughout — no session switching.
```

---

### 4. ☕ 电商网站模拟选购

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

*English prompt*

```
Open https://demo.opencart.com, search for "phone" in the search box, click into the first product, pick a color if one is offered and add it to the cart, then click the cart icon and tell me what's in the cart.
```

---

### 5. ⌨️ GitHub 富文本编辑器快捷键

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

*English prompt*

```
Open https://gitee.com/platon.AI/Browser4/issues/new. When the page finishes loading, type "test: Browser4 shortcut test" into the title field, then switch focus into the Markdown editor area of the body. Simulate the keyboard events Ctrl+B for bold, Ctrl+I for italic, and Ctrl+K for insert link. Finally use eval to tell me what document.getSelection() returns inside the editor. (Close the tab when done — do not actually create the issue.)
```

---

### 6. 🛝 拖拽 Slider 控件

*Drag a slider control*

- **难度**: 🔴 Hard
- **技术栈**: drag + mousedown/mousemove/mouseup / drag + mousedown/mousemove/mouseup

**描述**: 找到真实的 range slider,算好位置,drag 从左端点滑到右端点,读最终值。

*Find a real range slider, compute the coordinates, drag from end to end, then read the final value.*

**Prompt**:

```
打开 https://jqueryui.com/slider/ 这个真实的 jQuery UI Slider 演示页,
找到页面里那个 range slider 元素,
用 drag 把滑块从左端拖到最右端,
然后告诉我 slider 的 value 现在是多少(应该是 100)。
```

*English prompt*

```
Open https://jqueryui.com/slider/ — a real jQuery UI Slider demo page. Find the range slider element on the page, use drag to slide the handle all the way from the left end to the right end, then tell me what the slider's value is now (it should be 100).
```

---

### 7. 👁️ Hover 悬停触发 Bootstrap Tooltip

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

*English prompt*

```
Open https://getbootstrap.com/docs/5.0/components/tooltips/. Scroll down to the Tooltip example section, find the first element on the page that has data-bs-toggle="tooltip" (usually a button or a link), hover over it, wait 800 ms for the tooltip to appear, then tell me what text the tooltip shows and whether the triggering element's data-bs-original-title attribute matches the tooltip text.
```

---

### 8. ⭐ GitHub 仓库一键 Star

*Star a GitHub repo with one click*

- **难度**: 🟢 Easy
- **技术栈**: goto + click + 等待 / goto + click + wait

**描述**: 打开 Browser4 的 GitHub 仓库,找到 Star 按钮并点击,为项目点个赞。

*Open the Browser4 GitHub repo, find the Star button, and click it to give the project a thumbs-up.*

**Prompt**:

```
打开 https://github.com/platonai/Browser4,
等页面完全加载后,找到页面右上方的 Star 按钮(通常在 Fork 按钮旁边),
点击它为 Browser4 仓库点星,然后告诉我当前的 Star 数增加了多少。
```

*English prompt*

```
Open https://github.com/platonai/Browser4, wait for the page to fully load, find the Star button near the top-right (next to the Fork button), click it to star the Browser4 repo, then tell me how many stars the repo has now.
```

---

## 📊 结构化数据提取

*Structured data extraction*

用 SQL / XPath / CSS 选择器从 DOM 里精准抽数据,直接导出 JSON / CSV。

*Pull precise data out of the DOM with SQL / XPath / CSS selectors and export JSON / CSV directly.*

共 **7** 个案例

### 1. 🔗 Hacker News 全站链接 JSON 导出

*Export HN links as JSON*

- **难度**: 🟢 Easy
- **技术栈**: HTMLSnapshot + SQL / HTMLSnapshot + SQL

**描述**: 把 HN 首页上所有 a 标签的 href 和文字一次性导出为 JSON。

*Export the href and text of every anchor on the HN homepage as JSON in one pass.*

**Prompt**:

```
打开 https://news.ycombinator.com,把所有 a 标签的 href 和文字
用 JSON 数组格式导出,每个元素包含 "href" 和 "text" 两个字段,
注意只导出有实际文字内容的链接,去掉导航栏的重复项。
```

*English prompt*

```
Open https://news.ycombinator.com and export the href and text of every <a> tag as a JSON array where each element has "href" and "text" fields. Only export links that have actual text content, and deduplicate the navigation-bar repeats.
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

*English prompt*

```
Open https://news.ycombinator.com, use XPath to scrape all story titles, authors, and scores, and write them as a CSV file to hn_top.csv with a header row on the first line.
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

*English prompt*

```
Open https://gitee.com/platon.AI/Browser4/releases. Extract the last 5 releases — version number, publish date, and total downloads across each release's assets — and present them as a Markdown table.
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

*English prompt*

```
Open https://news.ycombinator.com, help me find the CSS selector that corresponds to "list items that have multiple children elements", and give me a selector I can use directly in a CSS query.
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

*English prompt*

```
Open https://baike.baidu.com/item/财富世界500强. Find the first two tables on the page (they should be the Fortune Global 500 stats tables), write each table's header and all row data as CSV, handling colspan and rowspan correctly so data does not shift. Finally tell me how many rows of data you output in total.
```

---

### 6. ♿ a11y 快照结构提取

*Extract structure from a11y snapshots*

- **难度**: 🟢 Easy
- **技术栈**: snapshot + boxes + a11y / snapshot + boxes + a11y

**描述**: 对真实新闻站做带 boxes 的 a11y 快照,统计 role 分布和可访问名称。

*Run a boxed a11y snapshot on a real news site, then tally role distributions and accessible names.*

**Prompt**:

```
打开 https://news.ycombinator.com,做一次带 --boxes 的 a11y snapshot,
告诉我页面里有多少个 role="heading" 的元素、它们的 aria-level 分布,
以及前 10 个 role="link" 的 accessible name。
```

*English prompt*

```
Open https://news.ycombinator.com and run an a11y snapshot with --boxes. Tell me how many role="heading" elements are on the page, their aria-level distribution, and the accessible name of the first 10 role="link" elements.
```

---

### 7. 🎯 真实 iframe 内元素定位

*Locate elements inside a real iframe*

- **难度**: 🔴 Hard
- **技术栈**: frames / frame + selector / frames / frame + selector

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

*English prompt*

```
Open https://the-internet.herokuapp.com/iframe. First list all frames on the page (you should see one iframe). Switch into that iframe, read the h1 text and count all <a> tags inside. Switch back to the main document, tell me how many <a> tags there are in it, then compare the two link counts and explain what relationship the iframe's content has to the main document.
```

---

## 🛒 电商自动化 · 调研 / 采集 / 运营

*E‑commerce automation · research / scraping / ops*

用 Amazon 作为示例:从关键词调研、竞品监控到批量采集,一个 Agent 完成整条链路。

*Use Amazon as the running example: keyword research, competitor monitoring, bulk scraping — one agent runs the whole pipeline.*

共 **9** 个案例

### 1. 🔍 Amazon 关键词搜索结果批量采集

*Bulk Amazon SERP scraping*

- **难度**: 🟡 Medium
- **技术栈**: fill + submit + HTMLSnapshot + XPath / fill + submit + HTMLSnapshot + XPath

**描述**: 在 amazon.com 搜一个关键词,把搜索结果页前 20 个商品的标题、当前价、原价、评分、评论数、是否 Prime、是否 Sponsored 一次性抓下来,导出 CSV。

*Search amazon.com for a keyword and scrape the first 20 results: title, current price, list price, star rating, review count, Prime badge, Sponsored flag — all exported to CSV.*

**Prompt**:

```
打开 https://www.amazon.com,搜索「wireless headphones」,等搜索结果页完全加载(可能需要滚动触发懒加载),抓取前 20 个商品的以下信息:

  - 标题
  - 当前价和原价(划线价)
  - 星级和评论数
  - 是否有 Prime 标记
  - 商品图 alt 文本
  - 是否 Sponsored(广告)

输出 CSV 文件 amazon_serp_headphones.csv,表头:
title,current_price,list_price,rating,reviews,prime,sponsored,image_alt

最后告诉我前 5 条和后 5 条的数据样例。
```

*English prompt*

```
Open https://www.amazon.com, search for "wireless headphones", wait for the results page to fully load (you may need to scroll to trigger lazy loading), then scrape the first 20 products:

  - Title
  - Current price and list (struck-through) price
  - Star rating and review count
  - Prime badge flag
  - Product image alt text
  - Sponsored (ad) flag

Export as CSV to amazon_serp_headphones.csv with header:
title,current_price,list_price,rating,reviews,prime,sponsored,image_alt

Finally show me a sample of the first 5 and last 5 rows.
```

---

### 2. 📦 Amazon 商品详情页深度采集

*Deep Amazon product-detail scraping*

- **难度**: 🔴 Hard
- **技术栈**: 多 tab + 多选择器 + JSON 聚合 / multi-tab + multi-selector + JSON aggregation

**描述**: 从搜索结果进入任意一个商品详情页,完整抓取:品牌、型号、规格表(Bullet Points)、产品描述、主图 URL、特色图片 URL、评论区第一条 Review 的标题和作者。抽取结果对齐 ChatGPT Benchmark 统一商品 Schema。

*Dive from SERP into any detail page and pull: brand, model, feature bullets, product description, main image URL, gallery image URLs, title and author of the top review. Output mapped to the ChatGPT Benchmark unified product schema.*

**Prompt**:

```
打开 https://www.amazon.com/s?k=wireless+headphones，
点进前 5 个自然排名结果（跳过 Sponsored）。

对每个详情页按 **统一商品 Schema** 采集：
  product_id（ASIN）、title、brand、price、currency、rating、
  review_count、availability、category（面包屑）、images（主图 + 缩略图）、
  attributes（产品规格键值对）、product_url、source。

合并成 products_headphones_deep.json，最后告诉我哪一个品牌的 attributes 字段最多。
```

*English prompt*

```
Open https://www.amazon.com/s?k=wireless+headphones and click into the first 5 organic results (skip Sponsored).

For each detail page collect fields aligned with a **unified product schema**:
  product_id (ASIN), title, brand, price, currency, rating,
  review_count, availability, category (breadcrumbs), images (hero + gallery thumbs),
  attributes (key-value product specs), product_url, source.

Merge into products_headphones_deep.json. Finally tell me which brand has the most attributes entries.
```

---

### 3. 🏆 Amazon Best Sellers 榜单采集

*Scrape Amazon Best Sellers*

- **难度**: 🔴 Hard
- **技术栈**: 分页 + 懒加载 + 多页合并去重 / pagination + lazy-load + multi-page dedupe

**描述**: 打开 Amazon Best Sellers 某个子品类页面,抓取 Top 50:排名、标题、价格、星级、评论数、商品链接,导出 JSON。

*Open a subcategory of Amazon Best Sellers and scrape Top 50: rank, title, price, stars, review count, product link — exported as JSON.*

**Prompt**:

```
打开 https://www.amazon.com/Best-Sellers/zgbs/,进入 Headphones 子品类。

连续翻页,抓取商品卡片的排名、标题、价格、评分、评论数、商品链接,凑够 50 条后合并去重。

输出 JSON 文件 best_sellers_headphones.json(格式 [{rank, title, price, rating, reviews, url}]),并告诉我前 10 名里有没有 Bose / Sony / Apple 的产品。
```

*English prompt*

```
Open https://www.amazon.com/Best-Sellers/zgbs/ and navigate into the Headphones subcategory.

Paginate through results, scraping rank, title, price, rating, review count, and product URL from each card. Collect and deduplicate until you have 50 items.

Export as best_sellers_headphones.json (shape [{rank, title, price, rating, reviews, url}]), and tell me whether Bose / Sony / Apple products appear in the top 10.
```

---

### 4. 🌍 跨站点比价:同一产品多国 Amazon 价格对比

*Cross-site price comparison across Amazon marketplaces*

- **难度**: 🔴 Hard
- **技术栈**: 多站点 + 关键词解析 ASIN + 落地页校验 + 多币种解析 / multi-site + keyword-based ASIN resolution + landing-page validation + multi-currency parsing

**描述**: 按商品名(比如 AirPods Pro)解析出当前在售的 ASIN,在 amazon.com / amazon.co.uk / amazon.de / amazon.co.jp 四个站采集价格、原价、Prime 状态、评论数和评分,用表格展示并列明解析到的 ASIN。

*Resolve a live ASIN from a product name (e.g. AirPods Pro), then collect price, list price, Prime status, review count and rating on amazon.com / amazon.co.uk / amazon.de / amazon.co.jp, formatted as a table that names the resolved ASIN.*

**Prompt**:

```
目标商品: AirPods Pro 第 2 代 (USB-C 版)。不要写死 ASIN —— ASIN 会下架、换版或改指向别的商品。

【1. 解析商品身份（每次运行都做）】
在 amazon.com 搜索 "AirPods Pro 2 USB-C"，取第一个标题含 "AirPods Pro" 的自然结果（跳过 sponsored 且品牌不符的卡片），记录它的 ASIN / 标题 / URL。
若搜索无结果或标题不匹配，按兜底候选列表逐个探测 /dp/<ASIN>（如 B0CHWRXH8B）：落地页标题出现 "Page Not Found"、"Looking for something?" 或标题不含 "AirPods Pro"，即判定该 ASIN 失效，换下一个候选。
把解析结果写进输出：resolved_asin 与解析来源 (serp / dp / fallback-candidates)。

【2. 采集】
用 resolved_asin 在 amazon.com、amazon.co.uk、amazon.de、amazon.co.jp 打开 /dp/<ASIN>，每个站采集：当前价（注意币种符号）、原价、Prime 状态、评论数、评分。
每个站都要校验落地页标题含 "AirPods Pro"；若该站没有这个 ASIN（Page Not Found、跳到别的商品、价格区为空），先用关键词 "AirPods Pro 2 USB-C" 在该站搜索并取首个匹配结果，仍无则把该站标为 not_listed。

【3. 输出】
对比表必须含 resolved_asin 和每站的 resolution(serp / dp / fallback / not_listed)；缺失值写 N/A，不得编造价格；最后说明哪个站最便宜、价差多大（跨币种比较时注明汇率来源）。
```

*English prompt*

```
Target product: AirPods Pro 2nd gen (USB-C). Do not hard-code an ASIN — ASINs get delisted, revised, or repointed to a different product.

[1. Resolve the product (on every run)]
Search amazon.com for "AirPods Pro 2 USB-C" and take the first organic result whose title contains "AirPods Pro" (skip sponsored cards from other brands); keep its ASIN / title / URL.
If the SERP is empty or nothing matches, probe /dp/<ASIN> for each fallback candidate (e.g. B0CHWRXH8B): a landing page titled "Page Not Found" / "Looking for something?", or one whose title lacks "AirPods Pro", invalidates that ASIN — move on to the next candidate.
Record resolved_asin and how it was resolved (serp / dp / fallback-candidates) in the output.

[2. Collect]
Open /dp/<resolved_asin> on amazon.com, amazon.co.uk, amazon.de, and amazon.co.jp; per site collect current price (local currency symbol), list price, Prime flag, review count, rating.
Verify every landing-page title contains "AirPods Pro"; if a marketplace does not carry that ASIN (Page Not Found, redirect to another product, empty price block), search that site for "AirPods Pro 2 USB-C" and use the first match; if there is still none, mark the site not_listed.

[3. Report]
The comparison table must include resolved_asin and each site's resolution (serp / dp / fallback / not_listed); write N/A for missing values and never invent a price. Finally state which marketplace is cheapest and the price spread (cite the FX source when converting currencies).
```

---

### 5. 📊 品类竞争格局调研

*Category-level competitive landscape survey*

- **难度**: 🔴 Hard
- **技术栈**: agent 翻页 + swarm query + seed file + eval 聚合 / agent pagination + swarm query + seed file + eval aggregation

**描述**: 搜索一个品类关键词,统计 Top 60 商品的价格带分布、评论量分布、评分分布,识别头部品牌和空白价格带。

*Run a keyword search, then profile the Top 60 by price buckets, review-count buckets, and rating distribution — flag dominant brands and under-served price bands.*

**Prompt**:

```
在 amazon.com 搜索 "running shoes men"，翻到第 3 页，并发采集这 3 页的商品数据（title / brand / current_price / rating / reviews / sponsored）。

合并后输出聚合统计：
  - 价格带分布: <$50, $50–$100, $100–$150, $150–$200, >$200
  - 评论量分布: <100, 100–1k, 1k–10k, >10k
  - 评分分布: <4.0, 4.0–4.3, 4.3–4.6, 4.6–4.8, 4.8–5.0
  - Top 5 品牌（按出现次数）

输出竞品简报，并回答：哪个价格带最密集？评论数和评分正相关吗？
```

*English prompt*

```
Search amazon.com for "running shoes men", paginate to page 3, and concurrently collect product data from all 3 pages (title / brand / current_price / rating / reviews / sponsored).

Aggregate and report:
  - Price buckets: <$50, $50–$100, $100–$150, $150–$200, >$200
  - Review-count buckets: <100, 100–1k, 1k–10k, >10k
  - Rating buckets: <4.0, 4.0–4.3, 4.3–4.6, 4.6–4.8, 4.8–5.0
  - Top 5 brands by frequency

Deliver a competitive briefing and answer: which price band is most crowded? Are reviews positively correlated with rating?
```

---

### 6. 🛒 模拟购物流程:搜索 → 加购 → 查看购物车

*Simulate shopping flow: search → add to cart → view cart*

- **难度**: 🟡 Medium
- **技术栈**: fill + click + 条件判断 + 弹窗处理 / fill + click + conditionals + popup handling

**描述**: 在 amazon.com 完整模拟一次无账号的购物流程:搜索关键词 → 进入详情页 → 选规格(如果有) → 加入购物车 → 查看购物车 → 记录当前总价,全程不真的下单。

*Run a full guest shopping simulation on amazon.com: search → enter detail → pick options if any → add to cart → view cart → record total price, never actually place an order.*

**Prompt**:

```
在 amazon.com 完整模拟一次无账号购物流程:搜索「portable bluetooth speaker」→ 点进第三个自然排名结果(跳过 Sponsored)→ 选规格(如有)→ 加入购物车 → 查看购物车。

最后告诉我购物车里有几件商品、每件的名称和数量、小计金额。

全程不要 Sign in,不要真的下单,完成后关闭 session。
```

*English prompt*

```
Run a full guest shopping simulation on amazon.com: search for "portable bluetooth speaker" → open the 3rd organic result (skip Sponsored) → pick options if any → add to cart → view cart.

Report how many items are in the cart, the name and quantity of each, and the subtotal amount.

Do not sign in and do not actually place an order. Close the session when done.
```

---

### 7. 💬 Amazon 商品评论批量采集

*Scrape Amazon reviews in bulk*

- **难度**: 🔴 Hard
- **技术栈**: 翻页 + 懒加载 + Read more 展开 + 多字段解析 / pagination + lazy-load + Read-more expand + multi-field parsing

**描述**: 从详情页进入 reviews 页面,连续翻页抓取前 50 条评论:评分、标题、评论者昵称、日期、评论正文、是否 Verified Purchase、是否 Vine 评论。

*Navigate from a detail page into the reviews page, paginate, and scrape the first 50 reviews: rating, title, reviewer nickname, date, body, Verified Purchase flag, Vine flag.*

**Prompt**:

```
目标 ASIN: B0CHWRXH8B (AirPods Pro 2)。

先打开 https://www.amazon.com/dp/B0CHWRXH8B 校验标题含 "AirPods Pro"（若显示 Page Not Found，说明该 ASIN 已失效，改用 amazon.com 搜索 "AirPods Pro 2 USB-C" 取首个匹配结果的 ASIN），
然后从 https://www.amazon.com/product-reviews/<ASIN>/ 开始，
按 "Most recent" 排序，连续翻页抓取前 50 条评论（去重后），
每条采集：评分、标题、评论者昵称、日期、正文、Verified Purchase 标记、Vine 标记、helpful_count。
合并写入 reviews_AirPodsPro2.json。

最后输出：Vine 评论占比、Verified Purchase 占比、评分分布（4–5 星 vs 3 星及以下）、评分 4 星以下的评论标题列表。
```

*English prompt*

```
Target ASIN: B0CHWRXH8B (AirPods Pro 2).

First open https://www.amazon.com/dp/B0CHWRXH8B and verify the title contains "AirPods Pro" (a "Page Not Found" page means the ASIN is dead — search amazon.com for "AirPods Pro 2 USB-C" and use the first matching result's ASIN).
Then start from https://www.amazon.com/product-reviews/<ASIN>/, sort by "Most recent", paginate, and scrape the first 50 unique reviews.
Each review: rating, title, reviewer nickname, date, body, Verified Purchase flag, Vine flag, helpful_count.
Merge and dedupe, write reviews_AirPodsPro2.json.

Finally report: Vine review share, Verified Purchase share, rating distribution (4–5 stars vs 3 and below), and list titles of reviews below 4 stars.
```

---

### 8. ⏰ 价格监控:Loop 定时巡检 + 差异告警

*Price monitoring: scheduled Loop + diff alerts*

- **难度**: 🔴 Hard
- **技术栈**: loop + swarm query + seed file + JSONL diff 告警 / loop + swarm query + seed file + JSONL diff alert

**描述**: 用 Loop 每小时巡检一组 ASIN 的价格。记录每次的 current_price、list_price、Prime 状态。价格发生变化时触发差异告警。

*Use Loop to poll a set of ASINs hourly. Record current_price, list_price, and Prime status each run. Emit an alert whenever a price changes.*

**Prompt**:

```
每小时巡检以下 5 个 ASIN 在 amazon.com 的价格，巡检 24 次。

【ASIN 稳定性】巡检前先解析一次商品身份：在 amazon.com 搜索商品名，取首个标题匹配结果的 ASIN，并用 /dp/<ASIN> 校验标题。
若某个 ASIN 在某一轮返回 Page Not Found、跳到别的商品或标题不再匹配，标记为 expired，用商品名重新解析出替换 ASIN 后继续巡检，
并在 price_log.jsonl 追加 {"event":"asin_resolved","old_asin":..,"new_asin":..}；巡检不得中断，也不得把失效 ASIN 的空价格写进日志。

巡检清单：
  B0CHWRXH8B — AirPods Pro 2 (USB-C)
  B0HJBFTL8S — Apple AirPods 5
  B0CQKQ5374 — Sony WH-1000XM5
  B09YHN9LG  — Bose QuietComfort Ultra
  B08N5WRWNW — AirPods Max

每次巡检记录 current_price、list_price、Prime 状态，追加写入 price_log.jsonl。
若某 ASIN 价格变动，打印告警：[ALERT] <ASIN> price changed: old=$X → new=$Y。
24 次后汇总：描述价格变化趋势、列出哪些 ASIN 发生过变动及幅度。
```

*English prompt*

```
Poll the following 5 ASINs on amazon.com hourly, 24 runs in total.

[ASIN stability] Resolve each product identity once before the loop: search the product name on amazon.com, take the first title match's ASIN, and verify its /dp/<ASIN> title.
If an ASIN returns Page Not Found, redirects to another product, or no longer matches its title in any run, mark it expired, re-resolve it from the product name and keep watching,
appending {"event":"asin_resolved","old_asin":..,"new_asin":..} to price_log.jsonl; never abort the loop and never log a price for an expired ASIN.

Watchlist:
  B0CHWRXH8B — AirPods Pro 2 (USB-C)
  B0HJBFTL8S — Apple AirPods 5
  B0CQKQ5374 — Sony WH-1000XM5
  B09YHN9LG  — Bose QuietComfort Ultra
  B08N5WRWNW — AirPods Max

Each run record current_price, list_price, and Prime status, appending to price_log.jsonl.
Alert on any price change: [ALERT] <ASIN> price changed: old=$X → new=$Y.
After 24 runs, describe the price-change trend and list which ASINs moved and by how much.
```

---

### 9. 🛍️ Shopware 6 后台商品上架

*Shopware 6 admin: add a new product*

- **难度**: 🟡 Medium
- **技术栈**: 后台登录 + 多步表单 + 商品持久化验证 / admin login + multi-step form + persistence verification

**描述**: 登录 Shopware 6 demo 后台,进入 Catalogues → Products,填写名称和价格,保存上架,验证商品列表里已经出现了新条目。

*Log into the Shopware 6 demo admin, navigate to Catalogues → Products, fill in name and price, save, and verify the new entry shows up in the product listing.*

**Prompt**:

```
目标站点: https://shopware6-demo.orbitvu.com (Shopware 6.7.16.2 公开 demo, 可稳定登录后台)。

1. 打开 https://shopware6-demo.orbitvu.com/admin, 用账号 admin / 密码 shopware 登录后台。
2. 左侧导航找到 Catalogues → Products, 点击进入商品列表页。
3. 点击 Add product 进入新增表单。
4. 填写必填字段: Name = "Browser4 测试商品", Price (gross) = 19.99, Tax rate 保持 Standard rate。
5. 点击 Save, 等页面保存完毕。
6. 回到产品列表, 验证新商品出现(总数 +1, 产品编号 SWXXXXX)。

告诉我新商品的产品编号、净价(系统自动算出)、以及列表当前的商品总数。
```

*English prompt*

```
Target: https://shopware6-demo.orbitvu.com (public Shopware 6.7.16.2 demo with stable admin access).

1. Open https://shopware6-demo.orbitvu.com/admin and log in with username admin / password shopware.
2. Find Catalogues → Products in the left sidebar and open the product listing.
3. Click Add product to enter the create form.
4. Fill in the required fields: Name = "Browser4 Test Product", Price (gross) = 19.99, Tax rate stays Standard rate.
5. Click Save and wait for the page to persist.
6. Return to the product listing and verify the new item is there (total count +1, product number SWXXXXX).

Report the new product's product number, the automatically-calculated net price, and the total product count in the listing.
```

---

## 📸 视觉输出与截图

*Visual output & screenshots*

整页截图、长图裁剪、特定元素高亮、PDF 导出——让结果看得见。

*Full-page shots, cropped long images, highlighted elements, PDF export — make results visible.*

共 **6** 个案例

### 1. 🖼️ 整页长截图

*Full-page long screenshot*

- **难度**: 🟢 Easy
- **技术栈**: fullPage screenshot / fullPage screenshot

**描述**: 把滚动条拉到底,截一张完整的长图。

*Scroll to the bottom and capture one complete long screenshot.*

**Prompt**:

```
打开 https://news.ycombinator.com,
对首页截一张完整长图,保存到 hn_home.png。
```

*English prompt*

```
Open https://news.ycombinator.com and take a full-page long screenshot of the homepage, save it to hn_home.png.
```

---

### 2. 🎯 Wikipedia 首图元素截图

*Screenshot Wikipedia lead image*

- **难度**: 🟢 Easy
- **技术栈**: element screenshot / element screenshot

**描述**: 只截 Wikipedia 页面右侧信息框里的主图,不截整个页面。

*Capture just the lead image from Wikipedia's info box, not the whole page.*

**Prompt**:

```
打开 https://baike.baidu.com/item/浏览器,
找到页面右侧信息框里的那张主图(通常在 <figure> 里),
只截它本身的图片区域,保存到 wiki_browser_lead.png,
最后告诉我这张图的 width × height 是多少像素。
```

*English prompt*

```
Open https://baike.baidu.com/item/浏览器. Find the lead image in the info box on the right side of the page (usually inside a <figure>), screenshot just that image area, save it to wiki_browser_lead.png, and tell me its width × height in pixels.
```

---

### 3. 📄 MDN 长文档 PDF 导出

*Export MDN doc to PDF*

- **难度**: 🟢 Easy
- **技术栈**: page.pdf / page.pdf

**描述**: 把 MDN 长文档打印成 PDF,保留排版和分页。

*Print an MDN long doc to PDF while keeping layout and pagination.*

**Prompt**:

```
打开 https://developer.mozilla.org/en-US/docs/Web/API/Element,
滚到页面底部确保所有图片都加载完毕,
然后把页面导出成 PDF,保存到 mdn_element.pdf,
A4 页面,纵向,边距适中。
```

*English prompt*

```
Open https://developer.mozilla.org/en-US/docs/Web/API/Element, scroll to the bottom of the page to make sure all images have loaded, then export the page as PDF, save it to mdn_element.pdf — A4, portrait, moderate margins.
```

---

### 4. 🔍 高亮 + 截图

*Highlight + screenshot*

- **难度**: 🟡 Medium
- **技术栈**: eval + screenshot / eval + screenshot

**描述**: 先给匹配的元素加高亮边框,再截图——标注出数据位置。

*Outline the matching elements first, then screenshot — marking where the data lives.*

**Prompt**:

```
打开 https://news.ycombinator.com,
给页面里所有 class 包含 "titleline" 的元素加一个黄色边框,
然后截整页长图保存到 hn_highlighted.png。
```

*English prompt*

```
Open https://news.ycombinator.com. Add a yellow border to every element whose class contains "titleline", then take a full-page long screenshot and save it to hn_highlighted.png.
```

---

### 5. 🌈 GitHub 配色采样调色板

*Sample GitHub's color palette*

- **难度**: 🟡 Medium
- **技术栈**: eval + computedStyle / eval + computedStyle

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

*English prompt*

```
Open https://gitee.com, wait for the page to fully load including all async requests. Use eval to read the body's background-color, h1 and h2 colors, link color, button background-color and border-color. Convert them all to hex, build a 5–6 color palette, and tell me what color family dominates the Gitee homepage.
```

---

### 6. 🔎 highlight 元素框标 + 截图

*Mark elements with highlight + screenshot*

- **难度**: 🟢 Easy
- **技术栈**: highlight + screenshot / highlight + screenshot

**描述**: 用 highlight 命令给匹配的元素画红色实线框,再截图保留标注。

*Use the highlight command to draw red solid boxes around matches, then screenshot to keep the marks.*

**Prompt**:

```
打开 https://news.ycombinator.com,
找出页面里所有包含 "Comment" 的链接,
用 highlight 给它们加 2px 红色实线边框,
再截整页保存到 hn_comment_links.png。
```

*English prompt*

```
Open https://news.ycombinator.com. Find all links on the page that contain the word "Comment", use highlight to give them a 2px solid red border, then take a full-page screenshot and save it to hn_comment_links.png.
```

---

## ⚖️ 多页面对比分析

*Page comparison*

同时打开多个页面,并排比较信息,输出差异报告。

*Open several pages at once, compare information side by side, and produce a diff report.*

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
https://gitee.com/mirrors/Puppeteer,
比较两个仓库的最新 release 版本号、发布时间、star 数,
用表格展示。
```

*English prompt*

```
Open https://gitee.com/platon.AI/Browser4 and https://gitee.com/mirrors/Puppeteer.
Compare the two repos' latest release version, publish date, and star count.
Present the results as a table.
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

*English prompt*

```
Search for "Browser4" and "Playwright" on GitHub separately, compare the star counts and language distribution of the top 3 results from each search, and list them in a table.
```

---

### 3. 📊 页面加载速度对比

*Compare page load speed*

- **难度**: 🟡 Medium
- **技术栈**: eval + performance API / eval + performance API

**描述**: 测量不同网站的 LCP、DOM ready、完整加载时间。

*Measure LCP, DOM ready, and full load time across different sites.*

**Prompt**:

```
分别打开 https://news.ycombinator.com 和 https://gitee.com/platon.AI/Browser4,
用 performance API 测每个页面的 domContentLoaded、loadEventEnd、
和资源请求总数,然后对比两站的加载性能。
```

*English prompt*

```
Open https://news.ycombinator.com and https://gitee.com/platon.AI/Browser4 separately. Use the performance API to measure each page's domContentLoaded, loadEventEnd, and total number of resource requests, then compare the load performance of the two sites.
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

*English prompt*

```
Open https://baike.baidu.com/item/网页爬虫, then open https://baike.baidu.com/item/浏览器自动化 and https://baike.baidu.com/item/Playwright. Compare the three entries: total page word count, number of h2 headings, lead paragraph length, and number of info-box fields on the right (if any). Summarize the differences in a table and tell me which entry has the most complete structure.
```

---

### 5. 📝 diff-snapshot 两次快照差异

*diff-snapshot between two captures*

- **难度**: 🟡 Medium
- **技术栈**: htmlsnapshot + diff-snapshot / htmlsnapshot + diff-snapshot

**描述**: 同一页面前后两次快照对比,自动标记新增/删除/变化。

*Compare two snapshots of the same page and flag additions, removals, and changes.*

**Prompt**:

```
打开 https://news.ycombinator.com,做第一次 HTMLSnapshot 存为 s1,
reload 页面后再做一次存为 s2,
用 diff-snapshot s1 s2,
告诉我有哪些链接发生了变化(新增 / 删除 / 文字改了)。
```

*English prompt*

```
Open https://news.ycombinator.com. Take a first HTMLSnapshot and save it as s1. Reload the page, take another and save it as s2. Run diff-snapshot s1 s2 and tell me which links changed — added, removed, or text altered.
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

*English prompt*

```
Open https://gitee.com/platon.AI/Browser4 with channel=chrome and channel=brave separately. For each, read document.title, navigator.userAgent, and the text of the first h2 in the README area. Finally tell me whether the two differ in UA string or in the first-screen rendering.
```

---

## 💾 文件操作与浏览器存储

*Files & browser storage*

把结果写成 JSON / CSV / Markdown / HTML,或保存 localStorage / cookies 用于下次续跑。

*Write results as JSON / CSV / Markdown / HTML, or persist localStorage / cookies to resume next time.*

共 **7** 个案例

### 1. 📝 Hacker News 首页转 Markdown

*Save HN homepage as Markdown*

- **难度**: 🟢 Easy
- **技术栈**: read + file write / read + file write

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

*English prompt*

```
Open https://news.ycombinator.com, extract the top 10 stories from the homepage and convert them to Markdown. Each entry should have four lines: title, score, author, link. Write the whole thing to a local file hn_digest.md, starting with a line "# Hacker News 今日精选".
```

---

### 2. 📥 GitHub 仓库页原始 HTML 下载

*Download raw HTML from GitHub repo*

- **难度**: 🟢 Easy
- **技术栈**: eval + file write / eval + file write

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

*English prompt*

```
Open https://gitee.com/platon.AI/Browser4, wait for the page to fully render, then write document.documentElement.outerHTML to a local file browser4_repo.html. Then parse it offline again with Python or Node and tell me whether the h1 content from both approaches matches.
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

*English prompt*

```
Open https://gitee.com/platon.AI/Browser4, wait for the page to fully render. Use eval to collect: document.title, navigator.userAgent, window.innerWidth × window.innerHeight, all localStorage keys and values, and every <meta> tag's name/content. Write all those fields into a JSON file github_env.json locally.
```

---

### 4. 🍪 Cookies / Storage 导入导出

*Import / export cookies & storage*

- **难度**: 🟡 Medium
- **技术栈**: storage.export / import / storage.export / import

**描述**: 把浏览器状态存成 JSON 文件,下次运行直接加载避免重新登录。

*Save browser state to a JSON file and load it next run to skip logging in again.*

**Prompt**:

```
打开 https://gitee.com,
把当前会话的所有 cookies、localStorage、sessionStorage
导出为一个 JSON 文件 github_session.json 保存到本地。
(下次运行时可以加载这个文件恢复登录状态。)
```

*English prompt*

```
Open https://gitee.com, export all cookies, localStorage, and sessionStorage from the current session as a JSON file github_session.json saved locally. (Next run you can load this file to restore the login state.)
```

---

### 5. 📤 Wikipedia 页面主图批量下载

*Batch download Wikipedia lead images*

- **难度**: 🟡 Medium
- **技术栈**: eval + HTTP download / eval + HTTP download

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

*English prompt*

```
Open https://baike.baidu.com/item/网页爬虫, find the src of the lead image inside the right-side info-box <figure>, and download it to downloads/wiki_images/web_scraping.jpg. Then open https://baike.baidu.com/item/浏览器 and https://baike.baidu.com/item/自动化测试, download each of their info-box lead images to downloads/wiki_images/, keeping the original filename or using a slug. Finally tell me which files you downloaded.
```

---

### 6. 🗃️ GitHub localStorage 精确读写

*Read/write GitHub's localStorage*

- **难度**: 🟡 Medium
- **技术栈**: storage-set / storage-get / storage-set / storage-get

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

*English prompt*

```
Open https://gitee.com. When the page has loaded, list every key in localStorage (you should see some Gitee-owned keys). Set b4_demo = the current timestamp (e.g. Date.now()). Reload the page and read localStorage again to confirm b4_demo is still there (it should be, since localStorage persists). Finally delete that key.
```

---

### 7. 📤 download 批量资源下载到目录

*Download resources into a directory*

- **难度**: 🟡 Medium
- **技术栈**: download + eval / download + eval

**描述**: 找到页面里的 img src/href 指向的资源,批量下载到指定目录,保持原始文件名。

*Find img/src/href targets, download them in bulk into a directory, keeping original filenames.*

**Prompt**:

```
打开 https://gitee.com/platon.AI/Browser4,
找出 README 区域里所有 <img> 标签的 src(包括相对路径转绝对路径),
download 其中前 3 张到 downloads/browser4_imgs/,
保持原始文件名,最后告诉我下载了哪些文件。
```

*English prompt*

```
Open https://gitee.com/platon.AI/Browser4. Find every <img> src inside the README area (resolve relative paths to absolute), download the first 3 of them to downloads/browser4_imgs/, keeping the original filenames. Finally tell me which files you downloaded.
```

---

## 🐝 Swarm 多浏览器并行

*Swarm parallel browsers*

创建 N 个独立 browser context,把 URL 列表 + X‑SQL 排队,后端自动调度并发执行。常配合代理池轮换 IP 使用。

*Spin up N isolated browser contexts, hand them a URL list + X‑SQL query, and the backend schedules everything automatically. Often paired with a proxy pool for IP rotation.*

共 **7** 个案例

### 1. 🛒 ScrapeMe Live 电商站并发采集 100 页商品

*ScrapeMe Live — scrape 100 product pages in parallel*

- **难度**: 🟡 Medium
- **技术栈**: agent 遍历 + swarm create + swarm query + seed file + X‑SQL / agent traversal + swarm create + swarm query + seed file + X‑SQL

**描述**: ScrapeMe Live 是一个专为爬虫练习设计的 WooCommerce 虚拟商店(scrapeme.live/shop),约 755 个商品、无反爬、结构规整。准备 seed file 放 100 个商品详情页 URL,swarm create 设并行度,一条 X‑SQL 全部跑完。

*ScrapeMe Live (scrapeme.live/shop) is a mock WooCommerce store built for scraping practice — ~755 products, no bot protection, clean structure. Prepare a seed file of 100 detail‑page URLs, set parallelism with swarm create, and one X‑SQL query pulls them all.*

**Prompt**:

```
目标站点: https://scrapeme.live/shop (WooCommerce 虚拟商店，约 755 个商品)。

先遍历列表页收集 100 个商品详情页 URL，然后并发采集每个详情页的：
  url、title、price、sku、image、categories。

输出 scrapeme_100.json 或 CSV。最后告诉我：
  100 个商品的价格分布（最低 / 最高 / 平均）、哪些 category 最频繁、有没有失败的 URL。
```

*English prompt*

```
Target: https://scrapeme.live/shop (mock WooCommerce store, ~755 products).

Collect 100 detail-page URLs from listing pages, then concurrently scrape each detail page for:
  url, title, price, sku, image, categories.

Export as scrapeme_100.json or CSV. Finally tell me:
  Price distribution across 100 products (min / max / mean), most frequent categories, and whether any URLs failed.
```

---

### 2. 📊 swarm status 轮询 batch 状态

*swarm status polling for batch progress*

- **难度**: 🟡 Medium
- **技术栈**: swarm status + batch-id + 失败重试 / swarm status + batch-id + retry on failure

**描述**: 短任务用 --wait 阻塞等完,长任务拿到 batch-id 后用 swarm status <batch-id> 反复查进度,不要盲目轮询单 task。

*Short jobs use --wait to block; long jobs save the batch-id and poll swarm status <batch-id> repeatedly instead of querying each task individually.*

**Prompt**:

```
创建 swarm 会话，seed file 放 50 个 URL，提交任务后拿到 Batch ID。
每隔 5 秒轮询一次 batch 状态，直到 completed=50 failed=0 pending=0。
如果出现失败，列出失败的 URL，修正后重试。
```

*English prompt*

```
Create a swarm session with 50 URLs in a seed file, submit the job and take the Batch ID.
Poll batch status every 5 seconds until completed=50 failed=0 pending=0.
If any jobs fail, list the failing URLs, fix them, and retry.
```

---

### 3. 🧠 多浏览器自动派活:一个队列谁空谁领

*Auto‑dispatch: one queue, whoever is idle takes the next job*

- **难度**: 🔴 Hard
- **技术栈**: 多次 swarm query + batch-id + 自动派单 / multiple swarm query + batch-id + auto‑dispatch

**描述**: 多个 seed file 可以分多次 swarm query 提交,每次独立产出 batch-id。调度器按 browser context 空闲情况自动派单,不需要手动绑定。

*Submit multiple seed files via several swarm query calls — each produces its own batch-id. The scheduler assigns each URL to whichever browser context is free, no manual binding needed.*

**Prompt**:

```
一个队列三类任务自动派活：
  - HN 首页前 5 条标题 + 分数（4 个 URL）
  - Wikipedia Featured article（4 个 URL）
  - httpbin.org/ip 返回的 origin（4 个 URL）

创建 2 个 browser context 并发提交三类任务，调度器自动在 context 间派单。
全部跑完后汇总三份结果，检查负载是否均衡。
```

*English prompt*

```
One queue, three job types, auto-dispatched:
  - HN top-5 titles + scores (4 URLs)
  - Wikipedia Featured article (4 URLs)
  - httpbin.org/ip origin (4 URLs)

Create 2 browser contexts and submit all three batches concurrently — the scheduler auto-routes jobs across contexts.
When finished, merge the three result sets and check load balance.
```

---

### 4. 🔀 Swarm + 代理池:批量轮换 IP

*Swarm + proxy pool: rotate IPs at scale*

- **难度**: 🔴 Hard
- **技术栈**: 代理池 + TEMPORARY + seed file / proxy pool + TEMPORARY + seed file

**描述**: 设 <code>proxy.rotation.url</code> 指向代理池轮换端点,<code>swarm create --profile-mode TEMPORARY</code> 让每个 context 换一次新出口 IP。

*Point <code>proxy.rotation.url</code> at your pool endpoint, then <code>swarm create --profile-mode TEMPORARY</code> rotates a fresh egress IP for each context.*

**Prompt**:

```
配置代理池轮换端点，创建 5 个使用临时 profile 的 browser context。
让每个 context 分别访问 httpbin.org/ip（共 10 次请求），
验证每个 context 是否拿到了不同的出口 IP。有重复就加大 context 数量重试。
```

*English prompt*

```
Configure a proxy-pool rotation endpoint. Create 5 browser contexts using temporary profiles.
Each context visits httpbin.org/ip (10 requests total) — verify that every context got a different egress IP. Retry with more contexts if duplicates appear.
```

---

### 5. 🗂️ Swarm + SEQUENTIAL:粘性 IP 场景

*Swarm + SEQUENTIAL: sticky IP for warm sessions*

- **难度**: 🔴 Hard
- **技术栈**: SEQUENTIAL vs TEMPORARY + 粘性 profile / SEQUENTIAL vs TEMPORARY + sticky profile

**描述**: <code>--profile-mode SEQUENTIAL</code> 让同一个 browser context 的多个任务共享同一份 cookie/profile,适用于需要"先登录、再多次访问保持登录态"的场景。

*<code>--profile-mode SEQUENTIAL</code> shares one cookie/profile across tasks on the same browser context — useful when you need "log in once, stay logged in across many requests".*

**Prompt**:

```
配置好代理池后，分别用两种 profile 模式跑相同的 httpbin.org/ip 任务：

  - SEQUENTIAL: 同一个 context 连续访问 9 次，应该返回 **同一个 IP**（粘性会话）
  - TEMPORARY: 每个 URL 一个新 profile，每次返回不同 IP

对比两种模式的结果，说明各自适用场景。
```

*English prompt*

```
With a proxy pool configured, run the same httpbin.org/ip task twice with two profile modes:

  - SEQUENTIAL: one context visits 9 times — should return the **same IP** each time (sticky session)
  - TEMPORARY: each URL gets a fresh profile — a different IP every time

Compare the two result sets and explain when each mode is appropriate.
```

---

### 6. 📡 多新闻站点并行采集 + 跨源头条汇总

*Multi‑news parallel scraping + cross‑source headline digest*

- **难度**: 🔴 Hard
- **技术栈**: 多次 swarm query + site‑specific X‑SQL + eval 后处理 / multiple swarm query + site‑specific X‑SQL + eval post‑processing

**描述**: swarm query **一次只接受一条 X‑SQL**,所以对不同 DOM 结构的站点要分多次 submit。先 warm-up 一轮统一 query(比如只抓 title + href),再对每个站点跑各自定制的 query。

*One swarm query call accepts **one X‑SQL**, so sites with different DOMs need separate submissions. First run a generic title+href query across all URLs, then a site‑specific refinement pass per homepage.*

**Prompt**:

```
5 个新闻首页（HN、Reddit r/tech、TechCrunch、The Verge、Ars Technica）
分三组并发采集（列表结构一组、卡片结构一组、独立结构一组），
跑完后合并所有结果，按标题文本去重，
统计每条新闻被几个源同时引用，输出热度分级简报（高 ≥3 站 / 中 2 站 / 单站）。
```

*English prompt*

```
5 news homepages (HN, Reddit r/tech, TechCrunch, The Verge, Ars Technica)
are split into 3 concurrent groups (list-like / card-like / standalone).
After scraping, merge all results, dedupe by normalized title text,
count how many sources reference each headline, and produce a heat-graded digest (hot ≥3 / medium 2 / single-source).
```

---

### 7. 🏗️ L4 Benchmark:跨测试站规模化抽取 + 统一商品 Schema

*L4 Benchmark: cross‑site extraction + unified product schema*

- **难度**: 🔴 Hard
- **技术栈**: L1/L2/L3 混跑 + 统一 Schema + 指标评估 / L1/L2/L3 mixed run + unified schema + metric scoring

**描述**: ChatGPT Benchmark 方案的核心:用统一商品 Schema 对多站点做同构抽取。Swarm 同时跑 L1/L2/L3 测试站,对比各站字段抽取的 Precision / Recall / Coverage / Resilience。

*Core of the ChatGPT Benchmark plan: extract across sites with a unified product schema. Swarm runs L1/L2/L3 test sites side‑by‑side, compare Precision / Recall / Coverage / Resilience per site.*

**Prompt**:

```
用 **统一商品 Schema** 跨 L1 / L2 / L3 测试站做同构抽取：
  - L1: books.toscrape.com
  - L2: scrapeme.live/shop
  - L3: quotes.toscrape.com/js

并发抽取后按 Schema 字段评估各站效果：
  Precision（值看起来对吗？）、Recall（哪些字段全站都抽到了？）、
  Coverage（每页抽了多少行 vs 页面总数）、
  Resilience（多套 fallback selector 哪套在各站上生效了？）
输出 "站点 × Schema 字段 × 抽取效果" 表格。
```

*English prompt*

```
Extract across L1 / L2 / L3 test sites using a **unified product schema**:
  - L1: books.toscrape.com
  - L2: scrapeme.live/shop
  - L3: quotes.toscrape.com/js

After concurrent extraction, score each site per schema field:
  Precision (does the value look correct?), Recall (which fields succeeded on all sites?),
  Coverage (rows per page vs actual count),
  Resilience (which of the fallback selector sets won per site).
Output a "site × schema field × extraction quality" table.
```

---

## 🤖 Agent 智能体 · 多步骤任务

*Agent · multi-step tasks*

自然语言驱动的复杂任务,代理会自己决定要点哪些按钮、填什么表单。

*Complex tasks driven by natural language — the agent decides which buttons to click and what to fill in.*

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

*English prompt*

```
Research the topic "AI browser automation" for me. Open DuckDuckGo and Bing, run one search on each, aggregate which companies/projects appear in the top 10 results of both. Pick the 5 most interesting ones, introduce each in one sentence, and attach the links.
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

*English prompt*

```
Compare Browser4 and Playwright for me. Look at each project's GitHub README, recent releases, and open issues count. Then open their respective official docs homepages and extract a one-sentence positioning description, which programming languages each supports, and the time of the most recent commit. Finally produce a structured comparison table.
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

*English prompt*

```
Run a health check on the following real pages. For each page record: HTTP status, final URL, whether the page title exists, whether h1 exists, how many clickable links there are, and whether body text length is > 100 characters.
  1. https://news.ycombinator.com
  2. https://gitee.com/platon.AI/Browser4
  3. https://baike.baidu.com/item/网页爬虫
  4. https://developer.mozilla.org/en-US/docs/Web/API/Document
Generate a final inspection report flagging any problematic pages (e.g. empty title or 404).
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

*English prompt*

```
Open https://gitee.com and check whether I'm already logged in. If not, stop and let me log in manually (tell me when you're done). After logging in, open https://gitee.com/platon.AI/Browser4, extract the last 5 issues from my own issue list, then save cookies locally as github_session.json for next time.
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

*English prompt*

```
Start agent-supervise mode: let the agent open https://gitee.com and attempt an automatic login (it will fail, because it needs account credentials). When the agent prompts me to log in manually, I log in and press Enter. The agent then continues: open the Browser4 repo and read the first screen of the README.
```

---

### 6. 🧠 agent interrupt / resume

- **难度**: 🔴 Hard
- **技术栈**: agent interrupt / resume / agent interrupt / resume

**描述**: 用 supervise 的 interrupt 打断正在跑的任务,换个 prompt 再 resume。

*Use supervise's interrupt to break into a running task, change the prompt, then resume.*

**Prompt**:

```
启动 agent 任务:打开 news.ycombinator.com,
等它开始执行 goto 时,用 interrupt 打断它,
然后改任务为:打开 gitee.com/platon.AI/Browser4,读最近 5 条 release,
resume 让它继续,等它最终完成后告诉我结果。
```

*English prompt*

```
Start an agent task: open news.ycombinator.com. While it is about to run the goto, interrupt it. Then change the task to: open gitee.com/platon.AI/Browser4 and read the last 5 releases. Resume and let it continue; when it finishes, tell me the result.
```

---

## 🔧 高级技巧 · 开发与调试

*Advanced techniques · dev & debug*

eval 注入 JS、对话框处理、iframe 穿透、网络拦截——深入到浏览器底层。

*Inject JS with eval, handle dialogs, pierce iframes, intercept network traffic — down into the browser internals.*

共 **7** 个案例

### 1. ⚡ 运行自定义 JS 批量改 HN 链接

*Run custom JS on HN links*

- **难度**: 🟡 Medium
- **技术栈**: eval DOM + screenshot / eval DOM + screenshot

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

*English prompt*

```
Open https://news.ycombinator.com and run the following JS inside the page context:
  document.querySelectorAll('a[href^="http"]').forEach(a => {
    a.setAttribute('target', '_blank');
    a.style.borderBottom = '1px dashed #58a6ff';
  });
Then take a full-page long screenshot and save it to hn_links_highlighted.png, and tell me how many external links on the page were modified.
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

*English prompt*

```
Open https://the-internet.herokuapp.com/javascript_alerts. There are three buttons on the page — click "Click for JS Alert", "Click for JS Confirm", and "Click for JS Prompt". Handle each with dialog.handle (accept the alert, dismiss the confirm, accept the prompt and fill in "Browser4"). After each, read the "You clicked:" result text below the buttons. Finally tell me what each of the three handlers showed.
```

---

### 3. 🖼️ iframe 穿透读取内部文档

*Pierce iframe to read its document*

- **难度**: 🔴 Hard
- **技术栈**: frame switching / frameset / frame switching / frameset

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

*English prompt*

```
Open https://the-internet.herokuapp.com/nested_frames. This page has a deeply nested frameset. First list all top-level frames on the page. Switch into each frame and read its body text. Then open https://the-internet.herokuapp.com/iframe, switch inside that <iframe> element, and read the h1 text inside. Finally tell me how the frame structures of the two pages differ.
```

---

### 4. 🎯 真实文件上传流程

*Real file upload flow*

- **难度**: 🔴 Hard
- **技术栈**: upload + file path / upload + file path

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

*English prompt*

```
Open https://the-internet.herokuapp.com/upload — this page has a real file input and an upload button. Upload any .md file from the project (AGENTS.md or README.md, for example), click the Upload button, then tell me the "File uploaded!" message shown after upload and whether the uploaded filename matches what I picked.
```

---

### 5. 🛡️ HN 网络请求拦截 / HAR 导出

*HN network interception / HAR export*

- **难度**: 🔴 Hard
- **技术栈**: network interception / network interception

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

*English prompt*

```
Open https://news.ycombinator.com. Wait for the page to finish loading including all XHR/fetch requests. List every network request produced by this navigation (method, URL, status, resourceType, transferSize), sort by transferSize descending, take the top 5, and export the full HAR to hn.har.
```

---

### 6. 🛡️ network-route / unroute 图片拦截

*Intercept and block image requests*

- **难度**: 🟡 Medium
- **技术栈**: network-route / network-requests / network-route / network-requests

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

*English prompt*

```
First open https://news.ycombinator.com and glance at it (confirm images are loading). Then add a network-route on the page that intercepts every request whose URL ends in .png or .jpg and returns status=204 with body="". Reload the page, list all requests that were routed away, take a new long screenshot and save it to hn_no_images.png, then unroute to restore normal loading.
```

---

### 7. ⚙️ HN 首页 CPU profile 导出

*HN homepage CPU profile*

- **难度**: 🔴 Hard
- **技术栈**: profiler-start / profiler-stop / profiler-start / profiler-stop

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

*English prompt*

```
Open https://news.ycombinator.com. Run profiler-start to begin a CPU profile. During the 10 seconds the profile runs, simulate browsing behaviour: scroll the page a few times, click a link, then go back. After 10 seconds run profiler-stop. Tell me the path of the profile result file, and list the top 3 time-consuming functions from the profiler output (function name and percentage of total time).
```

---

## 🗄️ HTMLSnapshot + X-SQL + PowerCSS

把 DOM 当成表,用 SQL 查——Browser4 独有的查询引擎。选器像列名,页面像一行数据。
加上 PowerCSS :expr() 伪选择器,按 width/height/left/char 等计算视觉特征过滤元素,再也不怕页面改了 DOM class。

*Treat the DOM as a table and query it with SQL — a Browser4‑unique engine. Selectors are columns, the page is a row.
Add PowerCSS :expr() pseudo‑selector to filter by computed visual features (width, height, left, char…), so markup class churn never breaks your scraper again.*

共 **6** 个案例

### 1. 📋 ScrapeMe Live 商品列表 SELECT(标准 CSS vs PowerCSS)

*SELECT products from ScrapeMe Live — CSS vs PowerCSS*

- **难度**: 🟢 Easy
- **技术栈**: htmlsnapshot query + SQL + PowerCSS :expr() / htmlsnapshot query + SQL + PowerCSS :expr()

**描述**: 打开 L2 电商测试站 ScrapeMe Live 首页,先按 DOM class 查一遍,再用 PowerCSS :expr() 按视觉特征查一遍,对比结果。

*Open L2 e-commerce test site ScrapeMe Live. Query once by DOM class, then again with PowerCSS :expr() by visual features — compare the two.*

**Prompt**:

```
打开 https://scrapeme.live/shop/ 做 HTMLSnapshot，
用两版 SQL 对比：标准 CSS vs PowerCSS :expr() 视觉特征过滤。

**标准 CSS 选择器**

  SELECT
    a.woocommerce-LoopProduct-link.href             AS product_url,
    a.woocommerce-loop-product__title.text          AS title,
    span.woocommerce-Price-amount.amount.text       AS price
  FROM li.product
  WHERE a.woocommerce-loop-product__title.text IS NOT NULL

**PowerCSS :expr() 视觉特征过滤**（跳过过窄 / 没图 / 文字太少的占位卡片）

  SELECT
    a.href                                          AS product_url,
    a.woocommerce-loop-product__title.text          AS title,
    span.woocommerce-Price-amount.amount.text       AS price,
    img.width                                       AS thumb_width
  FROM li.product:expr(width > 180 && img >= 1 && char > 10)
  WHERE a.woocommerce-loop-product__title.text IS NOT NULL
  ORDER BY img.width DESC

两边各取前 16 条，比较数量和字段差异。
```

*English prompt*

```
Open https://scrapeme.live/shop/, take an HTMLSnapshot, and compare two SQL approaches: plain CSS selectors vs PowerCSS :expr() visual filtering.

**Plain CSS selectors**

  SELECT
    a.woocommerce-LoopProduct-link.href             AS product_url,
    a.woocommerce-loop-product__title.text          AS title,
    span.woocommerce-Price-amount.amount.text       AS price
  FROM li.product
  WHERE a.woocommerce-loop-product__title.text IS NOT NULL

**PowerCSS :expr() visual filtering** (skip too-narrow placeholders / cards with no images / too little text)

  SELECT
    a.href                                          AS product_url,
    a.woocommerce-loop-product__title.text          AS title,
    span.woocommerce-Price-amount.amount.text       AS price,
    img.width                                       AS thumb_width
  FROM li.product:expr(width > 180 && img >= 1 && char > 10)
  WHERE a.woocommerce-loop-product__title.text IS NOT NULL
  ORDER BY img.width DESC

Take top 16 from each and compare count & field differences.
```

---

### 2. 🎯 Books to Scrape 按价格区间 WHERE 筛选

*WHERE filter by price range on Books to Scrape*

- **难度**: 🟡 Medium
- **技术栈**: WHERE + CAST + REPLACE + 数值比较 / WHERE + CAST + REPLACE + numeric comparison

**描述**: 在 L1 静态电商 Books to Scrape 上,用 WHERE + CAST + 比较运算符筛选出价格在 50~60 英镑之间的书。

*On L1 static e-commerce Books to Scrape, use WHERE + CAST + comparison operators to filter books priced between £50 and £60.*

**Prompt**:

```
打开 https://books.toscrape.com/catalogue/page-1.html 做 HTMLSnapshot，
先查所有书的标题和原始价格：

  SELECT h3.a.text AS title,
         p.price_color.text AS raw_price
  FROM article.product_pod
  WHERE h3.a.text IS NOT NULL

再用 CAST + WHERE 筛选价格 £50~£60 之间的：

  SELECT h3.a.text AS title,
         CAST(REPLACE(p.price_color.text, '£', '') AS DECIMAL(10,2)) AS price
  FROM article.product_pod
  WHERE CAST(REPLACE(p.price_color.text, '£', '') AS DECIMAL(10,2)) > 50
    AND CAST(REPLACE(p.price_color.text, '£', '') AS DECIMAL(10,2)) < 60
  ORDER BY price DESC

列出筛选结果。
```

*English prompt*

```
Open https://books.toscrape.com/catalogue/page-1.html, take an HTMLSnapshot.
First query all titles and raw price text:

  SELECT h3.a.text AS title,
         p.price_color.text AS raw_price
  FROM article.product_pod
  WHERE h3.a.text IS NOT NULL

Then use CAST + WHERE to filter books between £50 and £60:

  SELECT h3.a.text AS title,
         CAST(REPLACE(p.price_color.text, '£', '') AS DECIMAL(10,2)) AS price
  FROM article.product_pod
  WHERE CAST(REPLACE(p.price_color.text, '£', '') AS DECIMAL(10,2)) > 50
    AND CAST(REPLACE(p.price_color.text, '£', '') AS DECIMAL(10,2)) < 60
  ORDER BY price DESC

List the matching titles and prices.
```

---

### 3. 📊 ScrapeMe Live GROUP BY 品类聚合

*GROUP BY category aggregation on ScrapeMe Live*

- **难度**: 🟡 Medium
- **技术栈**: GROUP BY + COUNT + ORDER BY DESC / GROUP BY + COUNT + ORDER BY DESC

**描述**: ScrapeMe Live 侧边栏有商品品类,用 GROUP BY + COUNT 统计每个品类有多少件商品,找出最大品类。

*ScrapeMe Live has product categories in its sidebar. Use GROUP BY + COUNT to tally how many products each category holds and find the largest category.*

**Prompt**:

```
打开 https://scrapeme.live/shop/,做 HTMLSnapshot。
侧边栏里每个品类都是一个 <li class="cat-item"> 里面的 <a>,
<a> 文字包含品类名和商品数(比如 "Cricket (15)")。
用 SQL 把所有品类按名称聚合:

  SELECT a.text AS category_label,
         COUNT(*) AS entries
  FROM li.cat-item
  WHERE a.text IS NOT NULL AND a.text != ''
  GROUP BY a.text
  ORDER BY entries DESC

取前 10 行,告诉我哪个品类商品最多。
(提示:count 是页面上 li.cat-item 的出现次数,不是品类括号里的数字——括号里的数字也可以用 substring_index 单独 parse 出来做双重校验)
```

*English prompt*

```
Open https://scrapeme.live/shop/, take an HTMLSnapshot.
In the sidebar each category lives in <li class="cat-item"> containing an <a>.
The <a> text holds the category name and product count (e.g. "Cricket (15)").
Use SQL to aggregate categories by name:

  SELECT a.text AS category_label,
         COUNT(*) AS entries
  FROM li.cat-item
  WHERE a.text IS NOT NULL AND a.text != ''
  GROUP BY a.text
  ORDER BY entries DESC

Take the top 10 rows and tell me which category has the most items.
(Note: COUNT(*) reflects how many li.cat-item nodes appear on the page; the parenthesised number inside each label can also be extracted with substring_index for cross-checking.)
```

---

### 4. 🔗 Books to Scrape UNION 高分书 ∪ 高价书

*UNION high-rating ∪ high-price books on BtS*

- **难度**: 🟡 Medium
- **技术栈**: UNION ALL 跨条件 WHERE + CAST / UNION ALL across conditional WHERE + CAST

**描述**: Books to Scrape 的评分是 CSS class(star-rating One/Four/Five),价格在 .price_color。用 UNION ALL 把“4 星以上”和“£55 以上”两个结果集拼成一张表,看它们的交集。

*Books to Scrape stores rating as a CSS class (star-rating One/Four/Five) and price in .price_color. UNION ALL the "4+ stars" and "above £55" result sets to see where they overlap.*

**Prompt**:

```
打开 https://books.toscrape.com/catalogue/page-1.html 做 HTMLSnapshot。
评分在 class="star-rating Four/Five"，价格在 .price_color。
用 UNION ALL 把"4 星以上"和"£55 以上"两个结果集拼起来：

  SELECT 'high_rating' AS bucket,
         h3.a.text AS title,
         CAST(REPLACE(p.price_color.text, '£', '') AS DECIMAL(10,2)) AS price
  FROM article.product_pod
  WHERE div.star-rating.class LIKE '%Four%' OR div.star-rating.class LIKE '%Five%'

  UNION ALL

  SELECT 'high_price' AS bucket,
         h3.a.text AS title,
         CAST(REPLACE(p.price_color.text, '£', '') AS DECIMAL(10,2)) AS price
  FROM article.product_pod
  WHERE CAST(REPLACE(p.price_color.text, '£', '') AS DECIMAL(10,2)) > 55

  ORDER BY bucket, price DESC

列出结果，告诉我有没有书同时出现在两个 bucket 里（交集）。
```

*English prompt*

```
Open https://books.toscrape.com/catalogue/page-1.html, take an HTMLSnapshot.
Rating lives in class suffixes like class="star-rating Four/Five", price in .price_color.
Use UNION ALL to combine "4+ stars" and "above £55" result sets:

  SELECT 'high_rating' AS bucket,
         h3.a.text AS title,
         CAST(REPLACE(p.price_color.text, '£', '') AS DECIMAL(10,2)) AS price
  FROM article.product_pod
  WHERE div.star-rating.class LIKE '%Four%' OR div.star-rating.class LIKE '%Five%'

  UNION ALL

  SELECT 'high_price' AS bucket,
         h3.a.text AS title,
         CAST(REPLACE(p.price_color.text, '£', '') AS DECIMAL(10,2)) AS price
  FROM article.product_pod
  WHERE CAST(REPLACE(p.price_color.text, '£', '') AS DECIMAL(10,2)) > 55

  ORDER BY bucket, price DESC

List the results and tell me whether any titles appear in both buckets (the intersection).
```

---

### 5. 🔍 ScrapeMe Live snapshot-grep 价格正则

*snapshot-grep price regex on ScrapeMe Live*

- **难度**: 🟢 Easy
- **技术栈**: snapshot-grep -F + 正则 / snapshot-grep -F + regex

**描述**: 不写 SQL,直接用 snapshot-grep 在 ScrapeMe Live 里找两种模式:带两位小数的价格数字、以及 "Nike" 品牌字样。

*Skip SQL and use snapshot-grep on ScrapeMe Live for two patterns: two-decimal prices and the brand name "Nike".*

**Prompt**:

```
打开 https://scrapeme.live/shop/,做 HTMLSnapshot。

第一搜:用 -F (fixed string) 精确搜 "Nike",看看 Nike-branded 的商品卡片有多少处出现,
把周围上下文(比如产品标题的几行)一起输出。

第二搜:用正则模式搜价格——ScrapeMe Live 商品价格是 "£XX.XX" 这样的格式,
用 snapshot-grep 的默认正则模式搜 `£[0-9]+\.[0-9]{2}`,
统计全页匹配到多少个价格数字。

最后告诉我:
- Nike 相关的商品标题有哪些
- 页面上一共有多少个 £XX.XX 格式的价格
```

*English prompt*

```
Open https://scrapeme.live/shop/, take an HTMLSnapshot.

First search: use -F (fixed string) for a literal "Nike" — how many places on the page mention Nike-branded products? Output surrounding context such as a few lines around each match.

Second search: use regex mode to find prices — ScrapeMe Live prices follow the "£XX.XX" pattern.
Run snapshot-grep with regex `£[0-9]+\.[0-9]{2}` and count how many price numbers match across the page.

Finally tell me:
- Which product titles mention Nike
- How many £XX.XX-formatted prices are on the page in total
```

---

### 6. 📷 PowerCSS :expr() 商品主图 vs 缩略图识别

*PowerCSS :expr() — product main image vs thumbnails*

- **难度**: 🟡 Medium
- **技术栈**: PowerCSS :expr() + DOM_FIRST_ATTR/DOM_ALL_ATTR + DOM_LOAD_AND_SELECT / PowerCSS :expr() + DOM_FIRST_ATTR/DOM_ALL_ATTR + DOM_LOAD_AND_SELECT

**描述**: 电商详情页有一堆 <img>,但主图肯定最大。用 :expr(width>400) 一把筛出主图,:expr(width<200) 筛出缩略图,再也不用猜 DOM class。

*An e-commerce detail page has dozens of <img>s, but the hero image is always the biggest. Use :expr(width>400) for the main image and :expr(width<200) for thumbnails — no more guessing DOM classes.*

**Prompt**:

```
打开 ScrapeMe Live 任意一个商品详情页，做 HTMLSnapshot。
用 PowerCSS :expr() 按视觉特征识别主图和缩略图：

  -- 主图: 宽 > 300px 且高 > 300px
  SELECT DOM_FIRST_ATTR(DOM, 'img:expr(width>300 && height>300)', 'src') AS hero
  FROM DOM_LOAD_AND_SELECT('https://scrapeme.live/shop/', ':root')

  -- 缩略图: 宽 < 150px
  SELECT DOM_FIRST_ATTR(DOM, 'img:expr(width<150)', 'src') AS first_thumbnail,
         DOM_FIRST_ATTR(DOM, 'img:expr(width<150 && img.width<100)', 'src') AS smallest_thumbnail
  FROM DOM_LOAD_AND_SELECT('https://scrapeme.live/shop/', ':root')

列出 hero、first_thumbnail、smallest_thumbnail 三个 URL，
说明 PowerCSS 按视觉特征选择比硬编码 CSS class 更抗页面改版。
```

*English prompt*

```
Open any ScrapeMe Live product detail page and take an HTMLSnapshot.
Use PowerCSS :expr() to identify hero vs thumbnail images by visual features:

  -- hero: width > 300px and height > 300px
  SELECT DOM_FIRST_ATTR(DOM, 'img:expr(width>300 && height>300)', 'src') AS hero
  FROM DOM_LOAD_AND_SELECT('https://scrapeme.live/shop/', ':root')

  -- thumbnails: width < 150px
  SELECT DOM_FIRST_ATTR(DOM, 'img:expr(width<150)', 'src') AS first_thumbnail,
         DOM_FIRST_ATTR(DOM, 'img:expr(width<150 && img.width<100)', 'src') AS smallest_thumbnail
  FROM DOM_LOAD_AND_SELECT('https://scrapeme.live/shop/', ':root')

List the three URLs (hero, first_thumbnail, smallest_thumbnail) and explain why PowerCSS visual selectors are more resilient than hard-coded CSS classes.
```

---

## 🕷️ 爬虫 · Loop 定时 · Batch 脚本化

*Crawling · Loop scheduling · Batch scripting*

单个会话太简单?用 Loop 定时巡检出报告,Batch 串成工作流,WebMiner 带 checkpoint 批量跑。

*One session too simple? Use Loop for scheduled checks, Batch to chain commands into workflows, WebMiner for checkpointed bulk runs.*

共 **6** 个案例

### 1. ⏰ Loop 定时巡检 + 差异报告

*Scheduled Loop check + diff report*

- **难度**: 🔴 Hard
- **技术栈**: loop + diff-snapshot / loop + diff-snapshot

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

*English prompt*

```
Start a loop job that runs every 15 minutes:
  1) Open https://news.ycombinator.com
  2) Take an HTMLSnapshot
  3) Run diff-snapshot against the previous snapshot
  4) If anything changed, list the titles that were added or removed
Stop after 4 runs and give me the aggregated report of all 4 inspections.
```

---

### 2. 📜 Batch 连续操作脚本

*Batch script of chained steps*

- **难度**: 🟡 Medium
- **技术栈**: batch --bail / batch --bail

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

*English prompt*

```
Use batch to run these steps in order:
  open --fresh https://news.ycombinator.com
  goto https://gitee.com/platon.AI/Browser4
  snapshot --stdout
  screenshot screenshots/browser4_repo.png
  close
Tell me the result of each step. Fail on any error (--bail).
```

---

### 3. 🛒 WebMiner 商品详情页聚类分析

*Cluster product detail pages with WebMiner*

- **难度**: 🔴 Hard
- **技术栈**: crawl + webminer all + webminer views / crawl + webminer all + webminer views

**描述**: 先用 crawl / swarm 批量采集同一品类的 40 个商品详情页 HTML,再交给 WebMiner 做无监督聚类,自动发现页面结构模式并生成交互式 HTML 报告和 Excel 表格。

*First batch-crawl 40 product detail pages in the same category, then feed the HTML folder into WebMiner for unsupervised clustering — it auto-discovers page-structure patterns and produces an interactive HTML report plus Excel spreadsheets.*

**Prompt**:

```
先采集 demo.opencart.com 电子产品分类页下的 40 个商品详情页 HTML。
然后把 HTML 目录交给 WebMiner 跑完整流水线（encode → cluster → views），
让它自动发现页面结构模式、聚类分组。

打开 WebMiner 生成的交互式 HTML 报告，回答：
  分出了几个聚类？每个 cluster 有多少商品、共享什么结构特征？
  Top 特征维度有哪些？
把报告旁边的 .xlsx 路径也告诉我。
```

*English prompt*

```
First collect 40 product detail page HTML files from the electronics category on demo.opencart.com.
Feed the HTML directory into WebMiner's full pipeline (encode → cluster → views) — it auto-discovers page-structure patterns and clusters.

Open the generated interactive HTML report and tell me:
  How many clusters were detected? How many products per cluster and what structural pattern do they share?
  What are the top feature dimensions?
Also give me the paths of the .xlsx files beside the report.
```

---

### 4. 🔁 Loop 任务管理(暂停/续跑/停)

*Loop task management (pause/resume/stop)*

- **难度**: 🔴 Hard
- **技术栈**: loop pause/resume/history / loop pause/resume/history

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

*English prompt*

```
Start a loop job: every 5 minutes open https://news.ycombinator.com, take the title and a summary of the top 3 story titles, run 6 times total. Name the job "hn-titles". Pause it after 3 minutes, resume it 2 minutes later, and let it run to completion. Finally use loop history to list the 6 results and also give me the loop status JSON.
```

---

### 5. 🔌 scrape + summarize 组合

*scrape + summarize combo*

- **难度**: 🟡 Medium
- **技术栈**: scrape + summarize / scrape + summarize

**描述**: scrape 提取主文本,summarize 生成摘要,两个 CLI 命令串起来。

*scrape extracts the main text and summarize condenses it — two CLI commands chained.*

**Prompt**:

```
打开 https://news.ycombinator.com,
用 scrape 提取首页正文,
再用 summarize 生成一句话摘要,
最后把 scrape 的字符数和 summarize 的摘要一起给我。
```

*English prompt*

```
Open https://news.ycombinator.com. Use scrape to extract the homepage main body, then summarize to generate a one-sentence summary. Finally give me the scrape character count together with the summarize output.
```

---

### 6. 📄 整站转 LLM 就绪 Markdown

*Convert entire site to LLM-ready Markdown*

- **难度**: 🔴 Hard
- **技术栈**: crawl + scrape + HTML→Markdown 转换 + 目录生成 / crawl + scrape + HTML→Markdown conversion + sitemap

**描述**: 用 crawl 递归抓取整站 HTML,批量转成结构化 Markdown(保留标题层级、表格、代码块、图片引用),生成目录索引,直接丢给 LLM 做 RAG 或问答。

*Crawl an entire site, batch-convert HTML to structured Markdown (headings, tables, code blocks, image refs preserved), generate a table-of-contents index, and feed it straight to an LLM for RAG or Q&A.*

**Prompt**:

```
把 MDN Web Docs 的 Web API 子域爬取下来，批量转成 LLM 友好的 Markdown 包，供后续 RAG 问答。

整体流程：
  1) 递归爬取 Web API 文档目录（同域名、max-depth 2）
  2) 每页 HTML 提取主内容区（排除导航/侧边栏/页脚），
     保留标题层级、表格转 Markdown、代码块保留、图片替换为 ![alt](src) 引用
  3) 生成 Sitemap.md 目录索引（相对路径、页面标题、估算字符数）
  4) 确认文件数量和总字符数

最后告诉我：共转换了多少页、Sitemap 前 10 条是什么、最大的 3 个 .md 文件有多大。
```

*English prompt*

```
Crawl the MDN Web Docs Web API subdomain and batch-convert everything into an LLM-friendly Markdown bundle for RAG.

Pipeline:
  1) Recursively crawl Web API docs (same host, max-depth 2)
  2) For each HTML file, extract the main content area (strip nav / sidebar / footer),
     preserve heading levels, convert tables to Markdown, keep code blocks, replace images with ![alt](src)
  3) Generate Sitemap.md index (relative path, page title, estimated char count)
  4) Report total file count and total characters

Finally tell me: how many pages converted, the first 10 sitemap entries, and the 3 largest .md files by character count.
```

---

## 🖥️ CLI 精粒度 · 开发与调试

*Fine-grained CLI · dev & debug*

不想启动浏览器?attach 到已有的 Chrome。需要 state 续跑?cookie/localstorage 精确读写。

*Don't want to launch a browser? Attach to an existing Chrome. Need to resume state? Read and write cookies/localstorage precisely.*

共 **5** 个案例

### 1. 🔗 Attach 到现有 Chrome

*Attach to an existing Chrome*

- **难度**: 🟡 Medium
- **技术栈**: attach list → attach --cdp / attach list → attach --cdp

**描述**: 不想让 Browser4 启动新浏览器?用 CDP endpoint、Chrome 扩展,或本地 remote-debugging 端口直接 attach。

*Do not want Browser4 to launch a browser? Attach via a CDP endpoint, the Chrome extension, or a local remote-debugging port.*

**Prompt**:

```
列出当前能 attach 的浏览器通道。
然后 attach 到列表里的第一个(CDP endpoint),
告诉我它的版本、有多少个 tab、当前活跃的 URL。
```

*English prompt*

```
List all browser channels that can be attached to right now. Then attach to the first one in the list (a CDP endpoint). Tell me its version, how many tabs it has, and what the active URL is.
```

---

### 2. 🍪 GitHub Cookie 精确读写

*Precise cookie read/write on GitHub*

- **难度**: 🟡 Medium
- **技术栈**: cookie-list / cookie-get / cookie-set / cookie-list / cookie-get / cookie-set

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

*English prompt*

```
Open https://gitee.com. List all cookies currently set under the gitee.com domain. Find any cookie whose name contains "sid" or "session" (if present), and read its value, domain, and expires. Then set a test cookie: b4test=hello, path=/, domain=gitee.com. Refresh the page and list cookies again to confirm b4test was actually set. Finally delete it.
```

---

### 3. 💾 state-save / state-load

- **难度**: 🔴 Hard
- **技术栈**: state-save / state-load / state-save / state-load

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

*English prompt*

```
Open https://gitee.com and check whether I am logged in.
  - If logged in: state-save to github_state.json
  - If not: let me log in manually, wait for me to say "done", then state-save
Then close the session. In a fresh session, state-load github_state.json, open https://gitee.com again and verify the login state is preserved.
```

---

### 4. 📐 HN 响应式 Resize + 可见性验证

*Resize + visibility checks on HN*

- **难度**: 🟢 Easy
- **技术栈**: resize + is-visible + is-enabled / resize + is-visible + is-enabled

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

*English prompt*

```
Open https://news.ycombinator.com. First at desktop size (1440x900):
  - tell me how many visible news titles (a.titleline) are on the page
  - check whether the "More" link is visible
  - check whether the search box is in the viewport
Then resize to phone size 375x667 and read the same three metrics again. Finally resize back to 1440x900 and confirm the page is back to normal.
```

---

### 5. 📈 HN Web Vitals 性能采集

*Web Vitals on HN*

- **难度**: 🟡 Medium
- **技术栈**: vitals / web-vitals / eval / vitals / web-vitals / eval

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

*English prompt*

```
Open https://news.ycombinator.com. Wait for the page to fully load including all resources. Use vitals / web-vitals to collect Core Web Vitals for this navigation. Tell me LCP, FID, CLS, and how many milliseconds have passed since navigation started (performance.now()).
```

---

## 🌐 多浏览器策略 · 按任务选引擎

*Multi-browser strategy · pick the engine for the job*

不是每个任务都该用同一个浏览器。发 X 需要用户登录态 → attach 用户的日常 Chrome。小量不登录爬取 → headless 后台静默。大批量无人值守 → LightPanda Rust 原生。先 discover 找可用连接,再按任务属性挑最低扰动的方案。

*Not every task deserves the same browser. Posting to X needs user login state → attach their daily Chrome. Small non-logged scrapes → silent headless background. Bulk unattended → LightPanda, Rust-native. Discover available connections first, then pick the lowest-disturbance path the task allows.*

共 **8** 个案例

### 1. 📣 X / Twitter 发帖 — attach 用户浏览器

*Post to X — attach the user's daily browser*

- **难度**: 🔴 Hard
- **技术栈**: discover → attach --extension / open --headed + state / discover → attach --extension / open --headed + state

**描述**: 发帖、回复、点赞这类操作必须走用户已登录的 profile。attach --extension 零扰动接入,让代理复用用户的日常 Chrome/Edge session。

*Posting, replying, and liking must ride the user's logged-in profile. attach --extension plugs in with zero disturbance and reuses their daily Chrome/Edge session.*

**Prompt**:

```
任务:在 https://x.com 上发一条推,内容是「Browser4 多浏览器策略测试 🧪」。

需要复用用户已登录的 X 会话(不需要手动登录)。连接用户浏览器后打开发帖页面,填入内容并提交。完成后截图。

如果 discover 没找到已登录的 X 会话,让我手动登录一次再继续。
```

*English prompt*

```
Task: Post a tweet on https://x.com with the text "Browser4 multi-browser strategy test 🧪".

Reuse the user's already-logged-in X session (no manual login needed). Attach to their browser, open the compose page, fill in the text, and submit. Screenshot when done.

If discover finds no logged-in X session, ask me to log in once manually, then continue.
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
不登录前提下,抓取 HN (news.ycombinator.com) 和 Reddit (r/programming) 的今日热门前 5 条标题和分数。

对两个站点分别用后台无头浏览器打开、抓取、汇总成表,最后关闭两个 session。
```

*English prompt*

```
Without logging in, scrape the top 5 trending titles and scores from Hacker News (news.ycombinator.com) and Reddit (r/programming).

Open each site in a background headless browser, scrape, aggregate into one table, and close both sessions when done.
```

---

### 3. 🚀 大批量无人值守 — LightPanda Rust 浏览器

*Bulk unattended — LightPanda Rust browser*

- **难度**: 🔴 Hard
- **技术栈**: channel=lightpanda + swarm + proxy pool / channel=lightpanda + swarm + proxy pool

**描述**: LightPanda 是 Rust 从零构建的 AI 原生无头浏览器,非 Chromium 内核。启动更快、内存更小、天然适合代理池轮换、obey-robots 合规。大批量 Swarm/WebMiner/crawl 首选 channel=lightpanda。

*LightPanda is a Rust-native AI headless browser — not Chromium. Faster startup, smaller memory, proxy-pool friendly, robots-compliant. The default channel for bulk Swarm/WebMiner/crawl.*

**Prompt**:

```
用 LightPanda（Rust 原生无头浏览器）作为并发引擎，创建 4 个 browser context，
提交 3 类混排任务：
  - HN 首页前 10 条标题 + 分数
  - httpbin.org/ip（验证 IP 轮换）
  - DuckDuckGo 搜索前 5 条结果

汇总三批结果，关闭引擎释放资源。
```

*English prompt*

```
Use LightPanda (Rust-native headless browser) as the concurrent engine. Create 4 browser contexts and submit 3 mixed job classes:
  - HN homepage top 10 titles + scores
  - httpbin.org/ip (verify IP rotation)
  - DuckDuckGo search top 5 results

Aggregate the three batches and shut down the engine.
```

---

### 4. 🤝 混合策略:同一任务不同环节选不同浏览器

*Hybrid: pick a different engine per task stage*

- **难度**: 🔴 Hard
- **技术栈**: attach / channel=lightpanda / swarm / state / attach / channel=lightpanda / swarm / state

**描述**: 真实工作流很少只有一种需求。登录态获取、数据采集、结果发布三个环节各走最合适的引擎,流水线串起来。

*Real workflows rarely need only one engine. Login capture, data scraping, and result publishing each ride the fittest engine; chain them as a pipeline.*

**Prompt**:

```
调研竞品的官方博客 + Twitter 公开动态 + GitHub releases，然后把摘要发到 X。

流水线分三段：
  1) **登录获取** — attach 用户日常 Chrome，确认 X 登录态并保存（一次性，之后可复用）
  2) **数据采集** — 用 LightPanda 无头并发：爬虫抓博客、Twitter 公开搜索、抓 GitHub release notes
  3) **汇总发布** — 回到用户浏览器，把三批数据整合成 thread 发出去

只有发帖那步需要触达用户浏览器，全程零窗口零打扰。
```

*English prompt*

```
Research a competitor's blog + public Twitter activity + GitHub releases, then auto-post the summary to X.

Three-stage pipeline:
  1) **Login capture** — attach to the user's daily Chrome, confirm X login state, save for reuse (one-off)
  2) **Data capture** — headless LightPanda concurrent crawl: blog scraper, public Twitter search, GitHub release notes
  3) **Publish** — back to the user browser, weave three batches into a thread and post

Only the final post needs the user browser. Zero windows, zero disturbance throughout.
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
抓取 LinkedIn 某公司的 about 页面。LinkedIn 对无头探测敏感，需要升级：

  1) 先用无头尝试 → 被 Cloudflare challenge 挡住
  2) 升级到 **有头模式** 让人类手动过 CAPTCHA/Cloudflare、登录
  3) 登录成功后保存浏览器状态（state save）
  4) 后续所有后续任务直接加载 state 文件，继续用无头跑

一次升级，省 N 次后续。
```

*English prompt*

```
Scrape the about page of a company on LinkedIn. LinkedIn detects headless browsers, so escalate:

  1) Attempt headless first → blocked by Cloudflare challenge
  2) Escalate to **headed mode** — a human manually passes CAPTCHA/Cloudflare and logs in
  3) Save browser state after successful login (state save)
  4) All subsequent tasks load the state file and run headless again

One escalation buys N later runs.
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
同时用 Chrome、Brave、LightPanda 三个引擎打开 https://news.ycombinator.com，
采集每个引擎的 UA 字符串、页面标题、首屏加载时间、截图。

汇总对比：UA 差异、加载时间差异、有没有引擎渲染失败或元素缺失。
（LightPanda 是非 Chromium 内核，UA 里会自报 engine 名，这是最明显的差异点）
```

*English prompt*

```
Open https://news.ycombinator.com simultaneously in Chrome, Brave, and LightPanda engines.
For each, collect the UA string, page title, first-screen load time, and a screenshot.

Compare: UA differences, load-time differences, and whether any engine failed to render or is missing elements.
(LightPanda is non-Chromium — it reports its own engine name in the UA, the easiest difference to spot.)
```

---

### 7. 🔌 CDP attach 专用自动化浏览器 — 零窗口零打扰

*CDP attach to a dedicated automation browser*

- **难度**: 🟡 Medium
- **技术栈**: discover → attach --cdp <port> / discover → attach --cdp <port>

**描述**: 有人已经为自动化场景单独启动了带 CDP 的 Chrome(profile 是它自己的,auth 干净)。discover 会报告这个端口,attach --cdp 直接接入——零新进程,零新窗口,authorization 干净。

*Someone already launched a dedicated CDP Chrome for automation (profile owns its logins). discover reports the port — attach --cdp plugs straight in: no new process, no new window, clean authorization.*

**Prompt**:

```
场景: 运维同事已在服务器上启动了一个带 CDP 端口的专用 Chrome（有独立 profile、独立登录态）。
发现该浏览器后直接 attach，不需要再新启动浏览器。

attach 后可以正常打开页面、执行采集命令、取数据。

优势：零新进程、零新窗口、不碰用户日常浏览器、profile 持久登录态不丢。
```

*English prompt*

```
Scenario: ops already launched a dedicated CDP Chrome on the server with its own profile and login state.
Discover the browser and attach directly — no need to launch a new one.

After attach you can navigate, scrape, and extract data normally.

Benefits: zero new process, zero new window, does not touch the user's daily browser, profile persists with login state intact.
```

---

### 8. 💼 Boss 直聘 · 连接 ego-lite 搜索并采集职位截图

*Boss Zhipin · attach ego-lite, search, scrape & screenshot jobs*

- **难度**: 🔴 Hard
- **技术栈**: discover → attach --cdp ego-lite + HTMLSnapshot + 截图 / discover → attach --cdp ego-lite + HTMLSnapshot + screenshot

**描述**: Boss 直聘对无头探测敏感,直接 open --headless 大概率被登录墙拦截。用 ego-lite(反检测指纹浏览器)登录一次,discover 会自动发现它,attach --cdp ego-lite 零窗口接入,带着用户的登录态跑完整采集流水线。

*Boss Zhipin is sensitive to headless detection — open --headless almost always hits a login wall. Log in once with ego-lite (anti-detection fingerprint browser), discover picks it up automatically, attach --cdp ego-lite plugs in with zero disturbance, and the whole scrape pipeline rides the user's logged-in session.*

**Prompt**:

```
⚠️ 前置条件(需用户先手动完成,否则任务无法继续):
  启动 ego-lite 浏览器 → 在 ego-lite 里打开 https://www.zhipin.com 并登录 Boss 直聘 → 保持窗口打开

任务:
  1. 连接用户的 ego-lite 浏览器,利用其已登录的 Boss 直聘会话
  2. 搜索关键词「浏览器」
  3. 对搜索结果页上的每一个职位:
     - 打开职位详情页
     - 截图保存
     - 采集职位名、薪资、公司、工作地点、经验要求等关键字段
  4. 输出一份汇总表(Markdown 表格 + JSON),列出每个职位的核心信息和对应截图文件
  5. 完成后断开与 ego-lite 的连接(不要关闭浏览器进程)

补充:
  - 如果翻页或大量请求后出现滑块验证,提示用户手动过一次再继续
  - 需要跨多个关键词或多个城市时,扩展同样的流程即可
```

*English prompt*

```
⚠️ Prerequisites (user must complete first; task cannot proceed otherwise):
  Launch the ego-lite browser → open https://www.zhipin.com inside ego-lite and log into Boss Zhipin → keep the window open

Task:
  1. Attach to the user's ego-lite browser and ride its already-logged-in Boss Zhipin session
  2. Search the keyword「浏览器」
  3. For every job on the search-results page:
     - Open its detail page
     - Take and save a screenshot
     - Collect key fields: job title, salary, company, location, experience requirement, etc.
  4. Output a summary (Markdown table + JSON) listing each job's core info and its screenshot file
  5. When done, disconnect from ego-lite (do NOT kill the browser process)

Notes:
  - If a slider CAPTCHA appears after pagination or heavy request volume, prompt the user to pass it once manually, then continue
  - Extend the same flow across multiple keywords or cities when needed
```

---

## 🎛️ PowerCSS <code>:expr()</code> — 视觉特征选择器

*PowerCSS <code>:expr()</code> — visual feature selectors*

Browser4 独有的扩展:用 width / height / top / left / char / img / a / sibling / dep 等 13 个数值特征在 CSS 里过滤 DOM。页面结构会变,视觉布局不会变。

*A Browser4-only extension: filter the DOM in CSS with 13 numeric features such as width / height / top / left / char / img / a / sibling / dep. Page structure changes; the visual layout does not.*

共 **7** 个案例

### 1. 🛒 电商主图自动识别

*Auto-detect the main product image*

- **难度**: 🟡 Medium
- **技术栈**: :expr + DOM_FIRST_IMG / :expr + DOM_FIRST_IMG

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

*English prompt*

```
Open https://www.amazon.com/s?k=wireless+headphones. Use X-SQL + PowerCSS to find one hero image:
  SELECT DOM_FIRST_IMG(DOM, 'img:expr(width > 400)') AS hero
  FROM DOM_LOAD_AND_SELECT(CURRENT_URL, ':root')
Tell me the src and width × height of the hero image.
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

*English prompt*

```
Open https://news.ycombinator.com. Find the main content column:
  SELECT DOM_FIRST_TEXT(DOM, 'div:expr(width > 400 && left > 100 && char > 500)')
  FROM DOM_LOAD_AND_SELECT(CURRENT_URL, ':root')
List the width, left, char, and DOM_CSS_SELECTOR of the matching div.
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

*English prompt*

```
Open https://news.ycombinator.com. Measure separately:
  a) Navigation links: count and text-length distribution of a:expr(left < 50 && sibling > 10)
  b) Body story-title links: count and text-length distribution of a:expr(left > 100 && sibling < 5 && char > 10)
List the top 5 links from each class and compare their width and left feature differences.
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

*English prompt*

```
Open https://news.ycombinator.com. Filter out small divs, pure-image blocks, and nav blocks:
  SELECT DOM_TEXT(DOM), DOM_WIDTH(DOM), DOM_CHAR(DOM), DOM_IMG(DOM), DOM_A(DOM)
  FROM DOM_LOAD_AND_SELECT(CURRENT_URL,
    'div:expr(width > 200 && height > 30 && char > 100 && img == 0 && a < 5)')
ORDER BY DOM_CHAR(DOM) DESC
Take the top 5 rows and see whether they line up exactly with 5 story entries.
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

*English prompt*

```
Open https://www.amazon.com/s?k=laptop, resize to 1440x900. Measure the width distribution of all visible divs (filtered with expr:
  div:expr(width > 150 && width < 300 && height > 200 && height < 600)
), then tell me:
  - what the 50th-percentile width is
  - if you group all matching divs by their left value, how many columns you get (should be 3–4)
Resize again to 375x667 phone size and repeat, comparing how the column count changes.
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

*English prompt*

```
Open https://www.amazon.com/s?k=headphones, resize to 1440x900. Detect product cards in bulk:
  SELECT DOM_ALL_SLIM_HTML(DOM,
    'div:expr(img == 1 && a > 0 && width > 150 && width < 350 && height > 200 && height < 500 && char > 20)')
  FROM DOM_LOAD_AND_SELECT(CURRENT_URL, ':root')
Then tell me:
  - how many product cards matched
  - the width, height, char, img, and a counts of the first 3
  - if nothing matches, the viewport might be too small — resize to 1440x900 and try again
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

*English prompt*

```
Open any product page on https://www.amazon.com (find one you know well). Try to grab the hero image in this order:
  1) #landingImage → data-old-hires
  2) #imgTagWrapperId img → src
  3) img:expr(width > 400 && height > 400) → src
  4) img:expr(width * height > 100000) → src
Tell me which selector actually hit, and explain why the earlier ones did not (if any).
```

---

## 💻 编程辅助 · 在线 IDE / PR / 文档

*Coding assistant · online IDE / PR / docs*

从找答案到写代码到提 PR——让代理在真实开发工作流里跑起来。

*From finding answers to writing code to opening PRs — let the agent run inside a real dev workflow.*

共 **8** 个案例

### 1. 🔁 GitHub PR 自动 Review

*Auto-review a GitHub PR*

- **难度**: 🔴 Hard
- **技术栈**: click + 多 tab + diff 阅读 / click + multi-tab + diff reading

**描述**: 打开指定 PR 页面,读 diff,逐项给 review comment,最后总结是否能 merge。

*Open a PR, read the diff, leave review comments line by line, and conclude whether it can merge.*

**Prompt**:

```
打开 https://gitee.com/platon.AI/Browser4/pulls,找最新一个 open 的 PR,
进入 PR 页面后:
  1) 读标题和描述,总结 PR 要做什么
  2) 切换到 Files changed tab,读所有 diff
  3) 对每个改动文件给一句话的 review comment
  4) 最后用一句话判断:这个 PR 能不能 merge,需要改什么
(完成后不要真的提交 comment,只告诉我就好)
```

*English prompt*

```
Open https://gitee.com/platon.AI/Browser4/pulls and find the most recent open PR. Enter the PR page and:
  1) Read the title and description, summarise what the PR is trying to do
  2) Switch to the Files changed tab and read every diff
  3) Leave a one-sentence review comment for each changed file
  4) End with a one-line verdict: can this PR merge, and what still needs fixing
(Do not actually submit comments — just tell me)
```

---

### 2. 🧪 LeetCode 在线提交

*LeetCode online submission*

- **难度**: 🔴 Hard
- **技术栈**: contenteditable 填写 + click + 结果读取 / contenteditable fill + click + result read

**描述**: 打开指定题目,在编辑器里填代码,点 Run 跑测试,通过后 Submit。

*Open a problem, fill in code in the editor, click Run to test, and Submit once tests pass.*

**Prompt**:

```
打开 https://leetcode.cn/problems/two-sum/description/,
等页面加载完,找到代码编辑器(contenteditable),
把这段 Python 代码填进去:
  def twoSum(nums, target):
      seen = {}
      for i, x in enumerate(nums):
          if target - x in seen:
              return [seen[target - x], i]
          seen[x] = i
      return []
然后点 Run 按钮,告诉我测试结果(应该通过),
如果通过了再点 Submit,告诉我提交状态和 runtime 排名。
```

*English prompt*

```
Open https://leetcode.cn/problems/two-sum/description/. When the page finishes loading find the code editor (contenteditable), fill in this Python code:
  def twoSum(nums, target):
      seen = {}
      for i, x in enumerate(nums):
          if target - x in seen:
              return [seen[target - x], i]
          seen[x] = i
      return []
Then click the Run button and tell me the test result (should pass). If it passes, click Submit and tell me the submission status and runtime rank.
```

---

### 3. 🔍 Stack Overflow 问题搜索 + 最佳答案提取

*Search Stack Overflow + extract accepted answer*

- **难度**: 🟢 Easy
- **技术栈**: search + click + DOM 阅读 / search + click + DOM reading

**描述**: 在 SO 上搜一个编程问题,找 accepted answer,提取代码片段和核心解释。

*Search Stack Overflow for a question, find the accepted answer, and extract its code block plus the core explanation.*

**Prompt**:

```
打开 https://stackoverflow.com,
搜索 "Python asyncio gather vs as_completed",
点进第一个结果,告诉我:
  - 问题的标题和最高票数 answer 的作者
  - accepted answer 里的代码片段(<pre><code> 块)有几段
  - 用一句话概括 accepted answer 说的是什么
```

*English prompt*

```
Open https://stackoverflow.com, search for "Python asyncio gather vs as_completed", click into the top result, and tell me:
  - the question title and the author of the highest-scored answer
  - how many code blocks (<pre><code>) are in the accepted answer
  - a one-sentence summary of what the accepted answer says
```

---

### 4. 📝 CodePen 在线填代码并运行

*Fill code on CodePen and run it*

- **难度**: 🔴 Hard
- **技术栈**: 多 contenteditable + iframe eval + screenshot / multi contenteditable + iframe eval + screenshot

**描述**: 打开 CodePen 新建 pen,在 HTML / CSS / JS 三个面板分别填内容,看实时预览。

*Open CodePen to create a new pen, fill HTML / CSS / JS panels separately, and watch the live preview.*

**Prompt**:

```
打开 https://codepen.io/pen/,写一个最小的 Demo:

  HTML 面板放一个 h1 标题和一个「点我」按钮
  CSS 面板设置基础样式(居中、按钮 padding、蓝色标题)
  JS 面板绑定按钮点击事件 alert 一条消息

预览面板渲染出来后,验证 iframe 里的 h1 标题文字正确、按钮可点击、alert 能弹出。
```

*English prompt*

```
Open https://codepen.io/pen/ and build a minimal demo:

  HTML panel: an h1 heading and a "Click me" button
  CSS panel: basic styling (centered, button padding, blue heading)
  JS panel: wire the button click to show an alert

Once the preview panel renders, verify inside the iframe that the h1 text is correct, the button is clickable, and the alert fires.
```

---

### 5. 📚 MDN 文档查询 + 示例代码复制

*Look up MDN docs + copy the example*

- **难度**: 🟢 Easy
- **技术栈**: 搜索 + 结构化阅读 + 代码块提取 / search + structured reading + code block extraction

**描述**: 在 MDN 搜索一个 API,读它的参数表,复制页面里第一个 <pre> 代码块。

*Search MDN for an API, read its parameter table, and copy the first <pre> code block from the page.*

**Prompt**:

```
打开 https://developer.mozilla.org/,
在搜索框搜 "IntersectionObserver",
进入 API 文档页后:
  1) 告诉我它的三个构造参数(root / rootMargin / threshold)各是什么意思
  2) 把页面里第一个 <pre> 代码块的内容原样给我
  3) 这个 API 目前的浏览器兼容性怎样(Chrome / Firefox / Safari / Edge 都支持吗)
```

*English prompt*

```
Open https://developer.mozilla.org/, search the box for "IntersectionObserver", enter the API doc page and:
  1) Tell me what each of its three constructor parameters (root / rootMargin / threshold) does
  2) Give me the raw content of the first <pre> code block on the page
  3) What is the current browser support — do Chrome / Firefox / Safari / Edge all support it?
```

---

### 6. 🗒️ GitHub Release Note 自动整理

*Auto-generate GitHub release notes*

- **难度**: 🟡 Medium
- **技术栈**: 版本对比 + diff 阅读 + Markdown 生成 / version comparison + diff reading + Markdown generation

**描述**: 打开仓库 releases 页,对比最近两个版本之间的变化,按 feature / fix / chore 分类生成 release note 草稿。

*Open the repo releases page, diff the last two versions, and group changes into features / fixes / chores to produce a release-note draft.*

**Prompt**:

```
打开 https://gitee.com/platon.AI/Browser4/releases,
告诉我最近两个 release 的版本号和发布日期,
然后对比它们之间的 commits(如果页面上能看到的话),
按下面格式生成 release note 草稿:
  ## ✨ Features
  - ...

  ## 🐛 Fixes
  - ...

  ## 🔧 Chores
  - ...
如果 release 页面看不到 commit 列表,就打开 compare 链接手动读。
```

*English prompt*

```
Open https://gitee.com/platon.AI/Browser4/releases, tell me the version numbers and publish dates of the last two releases. Then compare the commits between them (if visible on the page) and draft release notes in this format:
  ## ✨ Features
  - ...

  ## 🐛 Fixes
  - ...

  ## 🔧 Chores
  - ...
If the release page does not show the commit list, open the compare link and read manually.
```

---

### 7. 📊 GitHub Actions CI 失败日志抓取与归因

*Pull GitHub Actions CI failure logs and root-cause*

- **难度**: 🟡 Medium
- **技术栈**: 多页导航 + 长日志滚动 + 错误定位 / multi-page nav + long-log scroll + error localisation

**描述**: 打开仓库 Actions 页,找最近一个失败的 workflow run,抓失败 job 的日志,告诉你哪行出了什么错。

*Open the repo Actions page, find the most recent failed workflow run, pull the failing job's log, and tell me which line errored and what the error was.*

**Prompt**:

```
打开 https://gitee.com/platon.AI/Browser4/actions,
找到最近一个失败的 workflow run(红色 X 标记),
进入 run 页面后:
  1) 告诉我 run 名称,触发分支,失败了几个 job
  2) 点进第一个失败的 job,滚到底部抓最后 30 行日志
  3) 用一句话判断这次失败的根因(编译错误 / 测试失败 / 网络问题 / 超时 / 其他)
```

*English prompt*

```
Open https://gitee.com/platon.AI/Browser4/actions, find the most recent failed workflow run (red X mark), enter the run page and:
  1) Tell me the run name, trigger branch, and how many jobs failed
  2) Click into the first failed job, scroll to the bottom and grab the last 30 lines of log
  3) Judge the root cause in one sentence (compile error / test failure / network / timeout / other)
```

---

### 8. 💣 本地写一个可运行的扫雷游戏

*Write a runnable Minesweeper locally*

- **难度**: 🟡 Medium
- **技术栈**: 本地文件写入 + 扫雷算法 + node --check 语法自检 / local file write + Minesweeper algorithm + node --check syntax

**描述**: 在 agent 工作目录里从零创建 index.html、style.css、game.js 三个文件,组合起来就是一个完整可玩的扫雷——左键揭开、右键标旗、计时器、0 区域自动扩散、胜负判定。写完后用 node --check 做一次语法自检。

*Create index.html, style.css, and game.js in the agent workspace — three files that together form a playable Minesweeper: left-click reveal, right-click flag, timer, flood-fill for zero regions, and win/loss detection. Run node --check for a syntax self-check after.*

**Prompt**:

```
在工作目录下创建 minesweeper/ 子目录，写三个文件（index.html + style.css + game.js），
组合成一个完整可运行的扫雷游戏网页。

核心要求：
  - 9×9 棋盘，10 颗地雷，首次点击时才布雷保证首击不踩雷
  - 左键揭开格子；右键切换标旗
  - 揭开空白格（周围 0 颗雷）时自动扩散
  - 顶部显示剩余雷数、重置按钮、秒级计时器
  - 踩雷 → Game Over；揭开所有非雷格 → You Win；两种情况都停止计时
  - 暗色主题 UI，三文件分离

不需要打开任何网站，纯本地写文件。
```

*English prompt*

```
Create a minesweeper/ subdirectory in the workspace and write three files (index.html + style.css + game.js) that together form a runnable Minesweeper web page.

Core requirements:
  - 9×9 board, 10 mines, mines placed lazily on first click so the first click is never a mine
  - Left-click to reveal a cell; right-click to toggle a flag
  - Blank cells (zero adjacent mines) auto-expand via flood-fill
  - Top bar: remaining mines counter, reset button, seconds timer
  - Mine hit → Game Over; all non-mines revealed → You Win; timer stops in both cases
  - Dark-theme UI, three files separated

Do not open any website — write files purely locally.
```

---

