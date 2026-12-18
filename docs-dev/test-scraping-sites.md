# 爬虫练习用电商网站清单

来源: https://chatgpt.com/s/t_6b0daea61ad08191b71dcc25b2793ce8
用途: showcase 案例 / e2e 测试 / 功能演示的目标站点备选
最后更新: 2026-12-16

---

## 难度分级(Benchmark 体系)

| Level | 核心能力 | 代表站点 |
|-------|---------|---------|
| **L1** | 静态 HTML + 翻页 + 字段抽取 | Books to Scrape / HN / MDN |
| **L2** | 电商列表 + 详情 + 分类 + 价格 | ScrapeMe Live / WooCommerce demo |
| **L3** | JS 渲染 + 异步加载 + 登录会话 + Shadow DOM | Quotes to Scrape / The Internet |
| **L4** | 跨站统一 Schema + 大规模并发 + API/GraphQL | ScrapeMe.dev / Catalog108 / swarm Benchmark |

---

## 已验证站点及 DOM Selectors

### ScrapeMe Live(L2,已验证 ✅)

- URL: https://scrapeme.live/shop/
- 规模: ~755 商品 / 48 页 / 每页 16 商品
- 结构: WooCommerce 虚拟商店,无反爬
- 纯 HTML,无 JS 渲染

**列表页**: `li.product` → `.woocommerce-loop-product__title` + `.woocommerce-Price-amount`

**商品详情页**:

| 字段 | CSS Selector | 状态 |
|------|-------------|------|
| title | `.product_title` | ✅ |
| price | `.woocommerce-Price-amount` | ✅ |
| sku | `.sku` | ✅ |
| image | `img.wp-post-image` | ✅ |
| categories | `.posted_in a` | ✅ (注意:**不是**标准 `.product_cat a`) |
| tags | `.tagged_as a` | 可选用 |

详情页 URL 格式: `https://scrapeme.live/shop/<slug>/index.html`
列表页分页: `/page/2/`, `/page/3/`, ... `/page/48/`

---

### Books to Scrape(L1,已验证 ✅)

- URL: https://books.toscrape.com/
- 规模: 1000 本书 / 50 页 / 每页 20 本
- 结构: Django 模板,**纯静态 HTML**(无 JS 框架,仅 jQuery 做少量交互)

**列表页**:

| 字段 | CSS Selector | 状态 |
|------|-------------|------|
| 标题链接 | `.product_pod h3 a` | ✅ 20 个元素 |
| 价格 | `.price_color` | ✅ |
| 评分 | `.star-rating`(class 后缀即为星级,如 `.star-rating Three` = 3 星) | ✅ |
| 封面图 | `.image_container img` | ✅ |

**详情页**:

| 字段 | CSS Selector | 状态 |
|------|-------------|------|
| 标题 | `.product_main h1` | ✅ |
| 价格 | `.product_main .price_color` | ✅ |
| 库存 | `.availability` | ✅ "In stock (22 available)" |
| 主图 | `.carousel img` | ✅ (注意:`img.thumbnail` 不存在) |
| 面包屑分类 | `.breadcrumb li` | ✅ 4 项:Home → Books → Poetry → A Light in the Attic |
| 详情表 | `.table-striped` 每行 `<th>` + `<td>` | ✅ 7 行键值对 |

---

### Quotes to Scrape(L3,已验证 ✅)

- URL: https://quotes.toscrape.com/
- 场景:普通分页 / JS 渲染(/js/) / 无限滚动(/scroll/) / 登录会话(/login) / 延迟加载(/js-delayed/)
- 推荐用 test/test 登录获取 session cookie

**登录页**:

| 元素 | CSS Selector | 状态 |
|------|-------------|------|
| CSRF token | `input[name=csrf_token]` hidden input | ✅ |
| 用户名 | `#username` 或 `[name=username]` | ✅ |
| 密码 | `#password` 或 `[name=password]` | ✅ |
| 提交 | `input[type=submit].btn-primary` | ✅ |

**登录后验证**:
- nav 从 "Login" 变 "Logout"
- 出现 "Top Ten tags" 侧边栏
- 每条 quote 增加 author "(about)" 链接

**JS 渲染页**(/js/):

| 字段 | CSS Selector | 状态 |
|------|-------------|------|
| 引用容器 | `div.quote` | ✅ 10 条 |
| 引用文本 | `.quote .text` | ✅ |
| 作者 | `.quote .author` | ✅ |
| 标签 | `.quote .tag` | ✅ 每条 1-5 个 |
| 分页 | `nav.pager` → `li.next` | ✅ 只有 Next 链接 |

⚠️ **关键点**:`/js/` 页面初始 HTML 不含 `.quote` 元素——数据通过内联 `<script>` 里的全局 `data` 变量注入,然后客户端渲染。需要浏览器完整执行 JS 后才能抓到。

---

### The Internet(L3,已验证 ✅)

- URL: https://the-internet.herokuapp.com/
- 场景:Dynamic Loading / Infinite Scroll / Shadow DOM / Nested Frames / Sortable Tables / Authentication / File Upload / Alerts

**动态加载**(/dynamic_loading/2):
- 点击 `#start > button` → `#start` 隐藏 → `#loading` 显示 → 5 秒后 `#finish` 出现
- 加载后内容:`<h4>Hello World!</h4>` 在 `#finish` 里
- 不要硬等 5 秒,应该 waitUntil `#finish` visible

**Shadow DOM**(/shadowdom):
- 2 个 `<my-paragraph>` 自定义元素,都有 `open shadowRoot`
- **`document.querySelector()` 无法穿透**,需要用 `element.shadowRoot.querySelector()`
- snapshot 工具能穿透,eval 里直接 querySelector 不能

**其他已有 showcase 覆盖**:
- `/iframe` → advanced 🎯 iframe 穿透
- `/javascript_alerts` → advanced 💬 dialog handle
- `/upload` → advanced 🎯 文件上传

---

## 第一梯队:专为爬虫设计,无反爬

| 名称 | URL | 规模 | 特点 | 推荐度 |
|------|-----|------|------|--------|
| **ScrapeMe Live** | https://scrapeme.live/shop | 755 商品 / 48 页 | WooCommerce 虚拟商店,DOM 可迁移生产 | ⭐⭐⭐⭐⭐ L2 |
| **Books to Scrape** | https://books.toscrape.com | 1000 本 / 50 页 | 经典教学站,纯静态,Django 模板 | ⭐⭐⭐⭐⭐ L1 |
| **ScrapeMe** | https://scrapeme.dev | 500 商品 | GraphQL / CSRF / robots.txt,有可验证评分 | ⭐⭐⭐⭐ L4 |
| **TestingURL.dev** | https://testingurl.dev/scraping | — | 测试 JSON-LD / Microdata / Open Graph / DataLayer | ⭐⭐⭐⭐ L2 |
| **Catalog108** | https://practice.scrapingcentral.com | 5000 商品 / 500 文章 | REST / GraphQL / WebSocket / 游标分页 | ⭐⭐⭐⭐ L4 |
| **Web Scraping.dev** | https://web-scraping.dev | — | 完整测试商店:商品 / 详情 / 购物车 / 登录 / 分页 | ⭐⭐⭐ L2 |
| **Magic Scraper Demo** | https://magicscraper.app/demo | 20 页 | Shadow DOM / iframe / 复杂结构,声明无反爬 | ⭐⭐⭐ L3 |

## 第二梯队:多场景测试

| 名称 | URL | 场景 | Level |
|------|-----|------|-------|
| **Quotes to Scrape** | https://quotes.toscrape.com | 分页 / JS / 无限滚动 / 登录 / 延迟加载 | L3 |
| **Scrape This Site** | https://scrapethissite.com/pages | 国家列表 / 搜索表单 / NHL / AJAX / iframe | L3 |
| **Web Scraper Test Sites** | https://webscraper.io/test-sites | 电商目录 / 分页 / Load More / 无限滚动 | L2 |
| **The Internet** | https://the-internet.herokuapp.com | Dynamic Loading / Shadow DOM / Frame / Auth / Upload / Alert | L3 |

## 第三梯队:真实电商(有反爬,仅研究用)

| 名称 | 重点研究方向 |
|------|-------------|
| WooCommerce 演示商店 | 电商 DOM / 商品 Schema |
| Etsy | 商品 / 卖家 / 评论 |
| eBay | 拍卖 / 价格 / 商品状态 |
| Newegg | 电子产品规格 / 价格 |
| IKEA | SKU / 商品变体 / 库存 |
| Shopify 商户 | 商品目录 / JSON 数据结构 |

---

## ChatGPT Benchmark 统一商品 Schema

```json
{
  "product_id": "...",
  "title": "...",
  "description": "...",
  "price": 0,
  "currency": "...",
  "availability": "...",
  "rating": 0,
  "review_count": 0,
  "brand": "...",
  "category": [],
  "images": [],
  "variants": [],
  "attributes": {},
  "product_url": "...",
  "source": "..."
}
```

### 考核指标

| 指标 | 含义 |
|------|------|
| Precision | 抽到的值是否看起来对(price 有 $£€ 符号? image 是 .jpg/.png?) |
| Recall | 哪些字段在所有站点都抽到了 |
| Coverage | 每页抽了多少行 vs 页面实际商品数 |
| Completeness | 分页完整率(能不能把所有页都爬完) |
| Success Rate | 页面访问成功率(status 200 且内容非空) |
| Resilience | 页面结构变化后恢复能力(selector 升级成本) |

---

## showcase 案例使用记录

| 案例分类 | 案例名称 | 目标站点 | 用法 |
|----------|---------|---------|------|
| swarm 🛒 | 并发 100 页商品 | ScrapeMe Live | agent 遍历入口页收集 100 详情页 URL → swarm query + X-SQL |
| swarm 📊 | 轮询 batch 状态 | ScrapeMe Live(seed file) | 50 URL seed file,带 --wait / 不带 --wait 演示 |
| swarm 🧠 | 多浏览器自动派活 | HN / Wikipedia / httpbin | 多次 swarm query + batch-id 对比负载 |
| swarm 🔀 | 代理池 IP 轮换 | httpbin.org/ip + 代理池 | TEMPORARY mode 验证出口 IP 多样性 |
| swarm 🗂️ | SEQUENTIAL vs TEMPORARY | httpbin.org/ip | 同一 context 粘性 IP 验证 |
| swarm 📡 | 多新闻站点并行采集 | HN / Reddit / TechCrunch / The Verge / Ars | 按 DOM 结构分 3 组 submit + 各自 batch-id |
| swarm 🏗️ | **L4 Benchmark 跨测试站统一 Schema** | Books to Scrape + ScrapeMe Live + Quotes to Scrape | L1/L2/L3 混跑 + 统一 Schema + Precision/Recall/Coverage 评估 |
| ecommerce 🔍 | Amazon SERP 批量采集 | Amazon | Amazon.com search → SERP 结果卡抽取 |
| ecommerce 📦 | **Amazon 详情页深度采集(对齐 Schema)** | Amazon.com dp/ | 14 字段严格对齐 Benchmark 统一 Schema |
| ecommerce 🏆 | Amazon Best Sellers | Amazon Best-Sellers | 榜单分页 + Top 50 |
| ecommerce 🌍 | 跨站比价 | amazon.com / .co.uk / .de / .co.jp | 同 ASIN 四国价格对比 |
| ecommerce 📊 | 品类竞争格局 | Amazon + swarm | 关键词搜索 → 翻页 → swarm query → eval 聚合 |
| ecommerce ⏰ | 价格监控 Loop | 5 Amazon ASIN | loop 定时 → 每次 swarm query --seed-file → JSONL diff |
| form 📮 | SauceDemo 登录购物 | saucedemo.com | 标准账号登录 → 选品 → 加购 → 结账 |
| form 🛒 | 电商选购 | demo.opencart.com | 搜索 → 选规格 → 加购 → 查看购物车 |
| form ⭐ | GitHub Star | GitHub | 登录 + 仓库页 + 点击 Star |
| form 🔐 | **Quotes to Scrape CSRF 登录** | quotes.toscrape.com/login | CSRF token + 登录 + 保持会话 + 登出(全新) |
| advanced 🔎 | iframe 穿透 | the-internet.herokuapp.com/iframe | frames / frame selector |
| advanced 💬 | dialog handle | the-internet.herokuapp.com/javascript_alerts | alert / confirm / prompt 处理 |

### 行业批次（2026-12-16 合入，12 类 / 60 例；第一批 24 例 + 第二批 36 例）

| 案例分类 | 目标站点（zh / en） | 用法 |
|----------|---------------------|------|
| industry-ecom 🛒 | Amazon 商品评价页 / 同站；淘宝商家后台 / Shopify admin | 评价翻页主题化；自有后台建 SKU + 截图 |
| industry-fin 💹 | cninfo / SEC EDGAR；天天基金 / Morningstar | 公告增量；多基金费率对齐 |
| industry-med 🏥 | DailyMed / 同站；ClinicalTrials.gov / 同站 | 说明书字段；试验状态 diff |
| industry-hr 🧑‍💼 | Boss 直聘 / Indeed；Boss 直聘 / LinkedIn Jobs | JD 对比；自有投递看板（只读） |
| industry-sales 📈 | Boss 直聘 / Indeed；G2 / 同站 | 招聘信号线索；评测站差评主题化 |
| industry-legal ⚖️ | gov.cn / Federal Register；国标公开 / ISO | 政策增量；标准状态分组 |
| industry-log 🚚 | Digi-Key / 同站；SF / UPS | 供应商交期对齐；自有后台运单异常 |
| industry-edu 🎓 | MDN / 同站；学信网招生简章 / MIT admissions | 文档目录转大纲；招生简章字段 diff |
| industry-travel 🧳 | 携程 / Booking；故宫+黄山+文旅部 / NPS | 酒店比价筛选；多站公告巡检 |
| industry-gov 🏛️ | 中国政府采购网 / SAM.gov；国家政务服务平台 / USA.gov | 采购公告增量；办事指南字段 diff |
| industry-media 📣 | HN+Reddit+The Verge / 同站；HN / 同站 | 品牌提及去重；正文来源清单 |
| industry-dev 🧑‍💻 | GitHub Advisories / 同站；HN+MDN+Wikipedia+GitHub+Python.org / 同站 | 漏洞公告筛选；页面冒烟截图 + 错误 |

### 行业批次第二批（2026-12-16 合入，每行业 +3 例）

| 案例分类 | 目标站点（zh / en） | 用法 |
|----------|---------------------|------|
| industry-ecom 🛒 | 淘宝后台 / Shopify；京东 / Walmart；京东 / eBay | 发货 SLA；活动规则对齐；新品增量 |
| industry-fin 💹 | 巨潮 / SEC EDGAR；天天基金 / Morningstar；支付宝 / PayPal | 财报字段；净值序列；对账单只读汇总 |
| industry-med 🏥 | DailyMed / 同站；PubMed / 同站；DailyMed / 同站 | 用法用量对齐；文献摘要；更新巡检 |
| industry-hr 🧑‍💼 | Boss 直聘 / Indeed；Boss 直聘 / Indeed；Boss 直聘 / LinkedIn | 简历初筛；薪酬区间；面试冲突检测 |
| industry-sales 📈 | 小米官网 / Apple；中国政府采购网 / SAM.gov；HubSpot / 同站 | 潜客画像；中标增量；CRM 回填 |
| industry-legal ⚖️ | 信用中国 / Federal Register；gov.cn / Federal Register；CNIPA / USPTO | 处罚公示；法规版本 diff；商标公告 |
| industry-log 🚚 | SF / FedEx；航运交易所 / Freightos；SF 客户后台 / SAP | 轨迹批量查询；运价指数；证照到期 |
| industry-edu 🎓 | 中国大学 MOOC / Coursera；清华官网 / MIT；MOOC 教师端 / Coursera | 课程大纲；师资字段；作业看板 |
| industry-travel 🧳 | 携程 / Booking；文旅部 / NPS；携程 / Booking | 航班规则；目的地攻略；团队订单核对 |
| industry-gov 🏛️ | gov.cn / Federal Register；国家政务平台 / USA.gov；国家政务平台 / USA.gov | 政策归档；公示筛选；材料清单对比 |
| industry-media 📣 | HN+36氪 / HN+Reddit；公众号历史页 / HN；公众号后台 / Blogger | 话题时间线；链接巡检；数据日报 |
| industry-dev 🧑‍💻 | MDN / 同站；PyPI+npmjs / 同站；GitHub Actions / 同站 | API 文档 diff；许可证清单；构建失败归类 |

**口径**：这 12 类共 60 例是大白话提示词演示，**未声明 selector，不作为 e2e selector 依据**；真实站按 ToS / robots.txt 复核，演示时被持续拦截就换同类型等价站（见 `docs/marketing/0draft/showcase-industry-batch-2026-12-14.md` §2.2），不改任务结构。

---

## 选站原则(用于新增案例时参考)

1. **第一梯队优先**:无反爬、结构稳定、不触发 Cloudflare
2. **L1 静态 HTML → Books to Scrape / HN**:纯服务端渲染,无 JS 依赖
3. **L2 电商 → ScrapeMe Live**:真实 WooCommerce DOM,selector 可迁移生产
4. **L3 JS/会话 → Quotes to Scrape / The Internet**:有 JS 渲染 + 登录会话 + Shadow DOM
5. **L4 Benchmark → swarm 跨站混跑**:Books to Scrape + ScrapeMe Live + Quotes to Scrape,用统一 Schema 做 Precision/Recall/Coverage 评估
6. **selectors 必须先验证**:新站点先用 browser_use agent 跑一遍真实页面,拿到准确 selector 再写案例
