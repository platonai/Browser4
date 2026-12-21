# 对机器人友好的视频网站清单

来源: https://chatgpt.com/ (内部对话)
用途: showcase 案例 / e2e 测试 / 视频站功能演示的目标站点备选
最后更新: 2026-12-01

---

## 分类体系

从 Browser4 的测试和网页数据采集角度,分成五类:

1. **开放视频资源库**:允许直接访问、下载视频文件
2. **开放视频 API**:提供结构化元数据、搜索和视频资源接口
3. **开源视频社区**:支持 RSS、ActivityPub、API 等机器可读协议
4. **视频测试站**:专门提供 MP4、WebM、HLS、DASH 等测试素材
5. **商业视频网站**:有一定公开访问能力,但需区分网页访问、视频播放和批量采集权限

---

## 一、专门提供视频测试素材的网站(最推荐)

这类网站非常适合做 Browser4 的自动化测试,因为视频资源相对稳定,而且可以直接获取媒体 URL。

### Test-Videos

- URL: https://test-videos.co.uk
- 特点:
  - MP4、WebM 等格式
  - Big Buck Bunny、Sintel 等开源电影
  - 不同分辨率、编码、文件大小
- 适合测试:视频元素定位、下载、媒体元数据解析

### Remotion Media

- URL: https://remotion.media
- 特点:
  - 约 132 个媒体测试素材
  - H.264、H.265、不同音频编码
  - 分辨率、帧率、容器格式等维度
  - 提供机器友好的 Markdown 目录
- 推荐度:⭐⭐⭐⭐⭐

### Shaka Player Demo

- URL: https://shaka-player-demo.appspot.com/demo/
- 特点:
  - DASH、HLS 流媒体协议
  - 多音轨、多语言字幕
  - DRM 测试资源
- 适合测试:复杂视频播放流程

### W3Schools HTML Video

- URL: https://www.w3schools.com/html/html5_video.asp
- 特点:
  - 简单 HTML5 video 元素
  - MP4 示例
  - 页面结构简单
- 适合测试:DOM 定位、播放控件

### 补充清单

持续维护的公开测试流: https://github.com/video-commander/public-test-streams
包含 MP4、WebM、HLS、DASH 以及 DRM 测试资源。

---

## 二、开放视频内容网站

更接近真实视频内容平台,适合测试 Agent 的搜索、浏览、翻页、视频详情页和媒体资源提取。

### Internet Archive Movies

- URL: https://archive.org/details/movies
- 特点:
  - 大规模历史视频和电影资料
  - 视频详情页、元数据、文件列表
  - 支持 Advanced Search API
- 适合测试:分页、搜索、详情页、下载链接提取
- 推荐度:⭐⭐⭐⭐⭐

### Wikimedia Commons Video Category

- URL: https://commons.wikimedia.org/wiki/Category:Videos
- 特点:
  - 大量开放授权视频
  - 文件页面包含描述、作者、许可协议
  - 自动转码产生多种格式
  - MediaWiki API 可用于搜索和提取元数据
- 适合测试:开放媒体资源、许可信息、文件格式、元数据
- 推荐度:⭐⭐⭐⭐⭐

### PeerTube

- URL: https://joinpeertube.org
- 特点:
  - 开源、去中心化视频平台
  - ActivityPub 联邦协议
  - REST API
  - 视频列表、频道、用户、评论、播放信息
  - 不同实例的页面和播放器实现可能不同
- 适合测试:现代视频社区完整业务流程、API、ActivityPub
- 推荐度:⭐⭐⭐⭐⭐

### NASA Image and Video Library

- URL: https://images.nasa.gov
- 特点:
  - 航天、科学、历史影像
  - 搜索 API
  - 结构化元数据
  - 视频资源和缩略图
- 适合测试:视频搜索、缩略图提取

### 交叉验证优势

开放资源的优势是可以将网页采集结果与 API 返回结果交叉验证。

---

## 三、商业视频网站(有条件友好)

需要区分是否允许机器人访问网页,以及是否允许通过 API 获取数据。

| 网站 | 机器人友好程度 | 主要特点 |
|------|---------------|---------|
| Vimeo | API 友好,网页爬取不友好 | 视频元数据、搜索、播放器 |
| Dailymotion | 需要检查 API 和访问政策 | 视频详情、频道、播放 |
| Twitch | API 友好 | 直播、频道、游戏分类 |
| YouTube | 官方 API 友好,自动化网页采集限制较多 | 搜索、频道、字幕、视频元数据 |
| Rumble | 需要逐项验证 | 视频、频道、评论 |

> **特别提醒**:Vimeo 明确禁止未经授权的网页 Scraping,推荐使用公开 API,并实施速率限制。

### 官方 API 文档

- Vimeo API: https://developer.vimeo.com/api/reference
- Twitch API: https://dev.twitch.tv/docs/api/
- YouTube Data API: https://developers.google.com/youtube/v3

---

## 四、Browser4 视频测试矩阵

不能只测试普通视频播放,视频页面涉及大量不同的浏览器行为。建议构建以下测试集:

| 测试维度 | 推荐网站或资源 | 测试内容 |
|---------|---------------|---------|
| 基础 HTML5 | W3Schools | video、source、controls |
| 直接 MP4 | Test-Videos | URL 提取、下载 |
| WebM | MDN | 格式兼容性 |
| HLS | Mux、Apple | m3u8、分片请求 |
| DASH | Shaka | MPD、动态码率 |
| 字幕 | Shaka | VTT、多语言字幕 |
| 视频搜索 | Internet Archive | 搜索、分页 |
| 视频元数据 | Wikimedia | 作者、许可、描述 |
| 社交视频 | PeerTube | 频道、评论、用户 |
| 商业视频 | Vimeo | API、嵌入、权限 |

### 直接测试资源

```
# MP4
https://www.w3schools.com/html/mov_bbb.mp4

# HLS
https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8

# DASH
https://storage.googleapis.com/shaka-demo-assets/sintel-mp4-only/dash.mpd

# HLS Live
https://demo.unified-streaming.com/k8s/live/stable/live.isml/.m3u8
```

---

## 五、Browser4 视频网站测试优先级

### 第一梯队

1. **Internet Archive**:测试大规模视频搜索、详情页、元数据和文件下载
2. **PeerTube**:测试现代视频社区的完整业务流程,以及 API、ActivityPub
3. **Wikimedia Commons**:测试开放媒体资源、许可信息、文件格式和元数据

### 第二梯队

4. **Test-Videos + Shaka**:建立播放器、媒体格式、字幕和流媒体协议的自动化测试集
5. **Vimeo**:测试商业视频网站的 API、嵌入和访问权限边界

### 三层测试策略

对视频类网站,最好将测试拆成三个独立层次:

1. **网页层**:机器人能否访问页面、获取视频列表和详情
2. **播放器层**:能否识别 video、iframe、播放状态、字幕及控制按钮
3. **媒体层**:能否识别 MP4、HLS、DASH、音视频分片、封装格式和元数据

这样才能真正测试一个 Agent 是否具备使用视频网站的能力,而不仅仅是能不能打开视频网站。

---

## 选站原则(用于新增 showcase 案例时参考)

1. **开放资源优先**:Internet Archive、PeerTube、Wikimedia Commons 这类开放资源可以将网页采集结果与 API 返回结果交叉验证
2. **测试素材站独立**:Test-Videos、Shaka、W3Schools 等专门用于媒体格式测试的站点单独列为格式测试案例
3. **商业网站谨慎**:商业视频网站(Vimeo、YouTube 等)通常禁止未经授权的网页 Scraping,推荐使用官方 API
4. **三层拆解**:视频站案例应覆盖网页层、播放器层、媒体层中的至少两层
