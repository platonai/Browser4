# ChatGPT 分享:Browser4 Web Scraping Benchmark 测试站推荐

原始链接:https://chatgpt.com/s/t_6b0daea61ad08191b71dcc25b2793ce8
抓取时间:2026-12-01
用途:showcase 案例 / e2e 测试 / 功能演示的目标站点参考

---

以下为页面完整原文:

## 你记得的应该就是 Books to Scrape

**Books to Scrape** — 专门为爬虫练习设计 — books.toscrape.com

1000 本虚拟图书,50 个分页,包含价格、评分、库存和详情页。
这是经典的 Web Scraping 教学网站,适合测试列表抽取、详情页遍历、分页、字段解析和数据完整性。

---

## 一、专门为爬虫测试设计的网站

以下这些尤其推荐。它们比直接拿真实电商网站做测试更适合建立可重复的 Benchmark。

### 1. Quotes to Scrape
- URL:quotes.toscrape.com
- 场景:
  - /page/1/: 普通分页
  - /js/: JavaScript 渲染
  - /scroll/: 无限滚动
  - /login/: 登录和会话
  - /js-delayed/: 延迟加载
- 适合:测试浏览器自动化、异步加载和会话管理

### 2. Scrape This Site
- URL:scrapethissite.com/pages
- 场景:
  - 国家列表
  - 搜索表单和分页
  - NHL 球队数据
  - AJAX 动态内容
  - iframe
- 适合:测试复杂网页交互

### 3. Web Scraper Test Sites
- URL:webscraper.io/test-sites
- 场景:
  - 电商产品目录
  - 分页
  - Load More
  - 无限滚动
  - 动态加载
- 适合:测试同一份商品数据在不同访问机制下的抽取效果

### 4. ScrapeMe(推荐做自动化 Benchmark)
- URL:scrapeme.dev
- 场景:
  - 19 种测试场景
  - 500 个电商商品
  - 真实房产列表模拟
  - 拍卖市场
  - GraphQL、CSRF、robots.txt
- 特点:提供可验证的测试结果和评分

### 5. Web Scraping
- URL:web-scraping.dev
- 场景:专门面向爬虫开发的测试商店,适合研究商品列表、详情、购物车、登录、分页及动态交互

### 6. The Internet
- URL:the-internet.herokuapp.com
- 场景:
  - Dynamic Loading
  - Infinite Scroll
  - Shadow DOM
  - Nested Frames
  - Sortable Tables
  - Authentication
- 适合:测试 Browser4 的底层浏览器控制能力

以上测试站的具体场景和入口可参考近期整理的测试站目录。

---

## 二、专门模拟真实电商的网站

这组更接近 Browser4 的网页结构化抽取场景。

### 1. ScrapeMe Live(优先推荐)
- URL:scrapeme.live/shop
- 特点:一个模拟 WooCommerce 的虚拟商店,约 755 个商品,约 48 页
- 适合测试:
  - 商品列表和详情
  - 商品图片和价格
  - 分类和分页
  - WooCommerce 风格的 DOM 结构

### 2. TestingURL.dev
- URL:testingurl.dev/scraping
- 特点:专门为爬虫设计的虚拟电商目录,支持商品列表、分类、详情页和多种结构化元数据
- 特别适合:测试 JSON-LD、Microdata、Open Graph 和 DataLayer 抽取

### 3. Magic Scraper Demo
- URL:magicscraper.app/demo
- 特点:虚拟商店,20 个不同测试页面,包括 Shadow DOM、iframe、复杂数据结构等。网站声明无登录、无反机器人检测,并允许自由测试。

### 4. Catalog108
- URL:practice.scrapingcentral.com
- 规模:
  - 5000 个模拟商品
  - 500 篇模拟文章
- 场景:
  - 商品筛选和游标分页
  - 无限滚动
  - REST、GraphQL 和模拟 WebSocket
  - 自动评分接口
- 适合:测试大规模数据抽取和不同数据访问协议

---

## 三、真实电商网站:研究机器人访问政策

如果你希望测试真实商业网站,而不只是模拟商店,可以先研究以下电商平台:

| 网站 | 重点研究 |
|------|---------|
| WooCommerce 演示商店 | 电商 DOM、商品 Schema |
| Etsy | 商品、卖家、评论 |
| eBay | 拍卖、价格、商品状态 |
| Newegg | 电子产品规格、价格 |
| IKEA | SKU、商品变体、库存 |
| Shopify 商户 | 商品目录、JSON 数据结构 |

注意:这些是值得研究的真实电商对象,并不是已经确认它们全部允许任意爬虫访问。真实站点应逐一检查 robots.txt、服务条款和访问限制。

还有一个很有价值的资源:Salience Ecommerce Crawler Index,它收集了 822 个电商网站在不同 AI 爬虫下的 robots.txt 规则,可以用来筛选真实电商测试对象。

---

## 四、建议:建立 Browser4 Web Scraping Benchmark

### 四个测试等级

| 等级 | 测试对象 | 核心能力 |
|------|---------|---------|
| L1 | Books to Scrape | 静态 HTML、分页、字段抽取 |
| L2 | ScrapeMe Live、WooCommerce | 电商列表、详情、分类、价格 |
| L3 | Quotes、The Internet | JS、异步加载、交互、Session |
| L4 | ScrapeMe.dev、Catalog108 | 复杂场景、API、游标、抗变化 |

### 统一商品数据 Schema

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

### 重点考核指标

- 字段准确率(Precision)
- 字段召回率(Recall)
- 商品覆盖率(Coverage)
- 分页完整率(Completeness)
- 页面访问成功率(Success Rate)
- 单商品采集成本(Cost per Product)
- 页面结构变化后的恢复能力(Resilience)

### 特别推荐优先跑

**Books to Scrape、ScrapeMe Live、TestingURL.dev、ScrapeMe.dev** — 这四个组合可以覆盖从传统爬虫到复杂电商数据挖掘的主要技术问题。

---

来源:ChatGPT 是 AI。使用即表示你同意我们的条款和隐私政策。聊天内容可能会被审核,并用于改进我们的 AI 模型。
