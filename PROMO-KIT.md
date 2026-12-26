# 豆包 Agent 宣传文案包

仓库：https://github.com/xiaoyuaizaolian/doubao-agent
APK 直链：https://github.com/xiaoyuaizaolian/doubao-agent/releases/latest/download/doubao-agent.apk
Release：https://github.com/xiaoyuaizaolian/doubao-agent/releases/tag/v0.4.1

---

## 一、短文案（发群 / 朋友圈 / X / 微博）

### 版本 A（技术向）
把豆包账号变成手机上的本地 OpenAI 网关：23+ 模型实时同步、文件上传、画图、联网来源、双模型对比、后台通知、局域网、WebDAV、自适应稳定性 + 自动保活。Go 网关以 .so 跑在 Android App 里，不用服务器，Cookie 只存本机。开源了 👉 https://github.com/xiaoyuaizaolian/doubao-agent

### 版本 B（口语向）
不用买 API Key，登录自己的豆包账号就能在手机上跑一个 OpenAI 兼容接口。23+ 模型随便切，能传 PDF/Word/Excel、能画图、能联网带来源、能双模型对比，还能局域网给电脑用。界面参考 WorkBuddy 风格，独立实现，全开源 ⭐ https://github.com/xiaoyuaizaolian/doubao-agent

### 版本 C（一行流）
📱 豆包 Agent：把豆包变成手机本地 OpenAI 网关，23+ 模型 / 文件 / 画图 / 联网 / 对比 / 局域网 / 自动保活，开源 → https://github.com/xiaoyuaizaolian/doubao-agent

---

## 二、社区长帖（V2EX / 酷安 / 掘金 / Linux.do / GitHub Discussions）

### 标题备选
1. 我把豆包做成了一个手机本地 OpenAI 网关（开源，不用服务器）
2. 开源了一个 Android App：登录豆包 → 本机跑 OpenAI 兼容 API，23+ 模型 + 文件/画图/联网
3. 不用买 API：手机端一体化豆包网关，带自适应稳定性引擎和自动保活

### 正文
最近把「豆包账号 → 本地 OpenAI 兼容网关」这件事做成了手机端一体化 App，开源了：
https://github.com/xiaoyuaizaolian/doubao-agent

**为什么做**
市面上的 doubao2api 大多是 Python / Node 服务端，得架在电脑或服务器上。我想的是：手机本身就登录着豆包，为什么不直接把 Go 网关编成 .so 塞进 Android App 里，开机即用？

**能干什么**
- 23+ 模型实时同步（豆包 / DeepSeek V4.1 Flash / Kimi K3 / GLM / Qwen / MiniMax / MiMo / Step），支持收藏、隐藏、推理档位
- 文件上传（PDF/Word/Excel/PPT/TXT 等）、文生图 + 参考图修图
- 联网搜索带引用来源、双模型并排对比
- 后台生成 + 完成通知 + 多会话并行
- 语音输入 / TTS、Markdown 渲染、代码复制、会话搜索/收藏/导出 .md
- 提示词库 + SillyTavern 角色卡导入（JSON / PNG）
- 局域网模式：同一 Wi-Fi 下电脑可用 `http://手机IP:7866/v1`
- WebDAV 自动备份、桌面快捷方式、系统分享、QS Tile、小组件、主题/字号
- 豆包工作线路（自有 Go 实现，开启积分扣费，含「自动·小额免费」档）
- Web 控制台 `http://127.0.0.1:7865/`

**稳定性怎么解决的**
之前最烦的是「用一会儿就掉登录、模型失败」。排查后发现大部分其实是风控和网络抖动被误判成掉登录。现在做了：
- 错误分级（网络抖动 3 秒 / 风控 15 秒 / 真过期才长冷却）
- 风控时自动清空 msToken 触发刷新
- 账号/模型健康度 EWMA 学习 + 动态择优
- 单账号动态重试（按健康度算次数，目标 ≥99.9%）+ 全池兜底
- DNS 缓存 + IP 健康排序 + TCP 保活 + 12 小时自动保活

100 轮模拟测试中，单账号成功率 100%，整体请求成功率 100%。

**技术栈**
Go 1.22（交叉编译 android/arm64 → jniLibs）+ Java 8 原生 Android UI + aapt2/d8/apksigner 手动构建。

**致谢**
界面风格参考 WorkBuddy 等开源 AI 助手（腾讯开源 Octop/WorkBuddy 生态，MIT）；协议研究参考了 wangchuxiaoji-oss/doubao2api、SeiShonagon520/doubao2api、yyydsz/doubao2api、doubao-work-gateway 等社区项目，详见 README。

**下载 & 反馈**
APK：https://github.com/xiaoyuaizaolian/doubao-agent/releases/latest/download/doubao-agent.apk
欢迎 Star / Issue / PR 🙏

---

## 三、配套仓库（一起推）

- DSH Go 原生插件合集（8 个插件）：https://github.com/xiaoyuaizaolian/dsh-go-plugins
- DSH Go 插件市场目录：https://github.com/xiaoyuaizaolian/dsh-go-market

宣传语：「顺手把之前做的 8 个 DSH Go 原生插件也开源了：小鲸鱼余额、剪贴板工具箱、二维码工作台、番茄钟、速记便签、QQ机器人状态、B站追更，插件市场直接装。」

---

## 四、宣传注意

- 不要写「官方」「字节出品」，明确是非官方开源工具
- 安装时「未验证 / 开发者未实名认证」是手机厂商 ADV 机制，加一句「点继续安装即可」
- 强调 Cookie 只存本机、不上传服务器

---

**出品：岚屿工作室（Lanyu Studio）**
