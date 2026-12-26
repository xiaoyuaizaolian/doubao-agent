# 豆包 Agent（Doubao Agent for Android）

[![Release](https://img.shields.io/github/v/release/xiaoyuaizaolian/doubao-agent?style=flat-square)](https://github.com/xiaoyuaizaolian/doubao-agent/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg?style=flat-square)](LICENSE)
[![Platform: Android](https://img.shields.io/badge/Android-8%2B%20arm64--v8a-blue.svg?style=flat-square)](https://github.com/xiaoyuaizaolian/doubao-agent/releases/latest)
[![Go](https://img.shields.io/badge/Go-1.22-00ADD8.svg?style=flat-square)](gateway/)
[![Star](https://img.shields.io/github/stars/xiaoyuaizaolian/doubao-agent?style=flat-square)](https://github.com/xiaoyuaizaolian/doubao-agent/stargazers)

把你的豆包账号变成手机上的 **本地 OpenAI 兼容网关 + AI 助手 App**。
Go 写网关，Java 写 Android 客户端，全部在本机运行，账号 Cookie 只存本机私有目录。

**[📥 下载最新版 APK](https://github.com/xiaoyuaizaolian/doubao-agent/releases/latest/download/doubao-agent.apk)** · **[⭐ 点个 Star](https://github.com/xiaoyuaizaolian/doubao-agent/stargazers)**

> **出品**：岚屿工作室（Lanyu Studio）

> **界面致谢**：界面设计与交互风格参考了 WorkBuddy 等开源 AI 助手项目（腾讯开源 Octop/WorkBuddy 生态，MIT），本项目的 Android 界面与网关代码为独立实现，未复制其源码。

---

## 亮点

- **23+ 模型实时同步**：自动抓取豆包网页菜单模型目录，支持收藏/隐藏、上下文窗口显示、推理强度档位
- **文件上传**：PDF / Word / Excel / PPT / TXT / CSV / Markdown / JSON，走 TOS/ImageX 上传后以附件发送
- **图片生成 / 修图**：文生图 + 参考图生图，多种比例，支持保存到相册，兼容 `/v1/images/generations`
- **联网搜索 + 引用来源**：可开关，回复末尾列出来源链接
- **双模型对比**：同一问题并排对比两个模型
- **后台生成 + 完成通知 + 多会话并行**：切换会话或退出 App 不中断，完成发通知并可直达会话
- **语音**：TTS 朗读 + 语音输入
- **Markdown 渲染**：代码复制、消息分享、`.md` 导出
- **会话管理**：搜索、收藏、改名、删除、分享
- **提示词库 / 角色卡**：多套系统提示词，导入 SillyTavern 角色卡 JSON / PNG
- **局域网模式**：同一 Wi-Fi 下电脑/平板可用 `http://手机IP:7866/v1` 调用
- **WebDAV 自动备份**：支持立即备份、恢复、回复后自动备份
- **桌面快捷方式 / 系统分享 / 主题与字号 / QS Tile / 桌面小组件**
- **用量统计**：按天条形图、今日按模型统计
- **豆包工作线路**：自有 Go 实现，可消耗豆包工作额度池（签到/邀请赠送），含「自动·小额免费」档
- **自适应稳定性引擎**：账号/模型健康度学习、全池重试、单账号动态重试、自适应退避、DNS 缓存与 IP 健康排序、TCP 保活、msToken 自动刷新、错误分级、12 小时自动保活
- **Web 控制台**：`http://127.0.0.1:7865/`

## 架构

```
Android App (Java, arm64)
   └── Go 网关 (libdoubao2api.so, 127.0.0.1:7865)
         ├── OpenAI 兼容 /v1/chat/completions, /v1/models, /v1/images/generations
         ├── 豆包网页对话线路 (samantha / chat/completion)
         ├── 豆包工作线路 (自有实现, aid=1044603, 开启积分)
         └── 自适应稳定性引擎 + 自动保活
```

## 快速开始

1. 安装 APK（Android 8+ / arm64-v8a）
2. 打开 App →「账号」→「登录豆包（WebView）」→ 登录 → 右上角「保存登录」
3. 回到总览，网关自动运行，API Key 在首页显示
4. 在「助手」开始对话，或用任意 OpenAI 客户端连接：
   - Base URL：`http://127.0.0.1:7865/v1`
   - API Key：App 首页显示的 `sk-...`


## 反馈与交流

- 本项目 Discussions：https://github.com/xiaoyuaizaolian/doubao-agent/discussions
- 官方 DSH Go Show and tell 介绍帖：https://github.com/ccch1mneyyy/dsh-Go/discussions/4504
- 插件合集：https://github.com/xiaoyuaizaolian/dsh-go-plugins

## 致谢与相关项目

本项目站在开源社区的肩膀上，以下项目在协议研究与设计思路上给了重要参考（排名不分先后）：

- [wangchuxiaoji-oss/doubao2api](https://github.com/wangchuxiaoji-oss/doubao2api) — 豆包客户端 API 逆向与 OpenAI 兼容多模态能力
- [SeiShonagon520/doubao2api](https://github.com/SeiShonagon520/doubao2api) — 基于本地浏览器运行时的豆包网页端 API 桥接
- [yyydsz/doubao2api](https://github.com/yyydsz/doubao2api) — Go 实现的豆包工作模式 → OpenAI 兼容网关
- [3294798852/doubao-work-gateway](https://github.com/3294798852/doubao-work-gateway) — 豆包工作跨平台网关与设备上下文协议
- WorkBuddy / 腾讯开源 Octop 生态 — 界面风格参考

与上述项目相比，本项目的侧重点是**手机端一体化**：Go 网关以 native so 形式运行在 Android App 内，配合原生客户端、自适应稳定性引擎与自动保活，开箱即用、无需服务器。

## 构建

需要 JDK 21、Go 1.22、Android SDK（build-tools 35.0.0、android-13 platform）、aapt2、zipalign。

```bash
./build.sh          # 构建主 APK（含 Go 网关 so + 签名）
./build-signer.sh   # 构建可选的硬件签名器
```

签名私钥不随源码发布：`build.sh` 需要本机加密保险库 `/root/.doubao-signing/`（双层 AES-256-GCM + scrypt），缺失会直接拒绝构建，不会生成新签名。

## 安全与隐私

- Cookie 与 API Key 只保存在本机私有目录，不上传任何服务器
- 备份文件可选包含账号凭据，请妥善保管
- 不包含任何第三方插件代码；豆包工作线路为独立 Go 实现，协议参考公开文档与开源实现

## 免责声明

本项目为个人学习与本地工具，非字节跳动官方产品。豆包接口可能随时变动；请遵守相关服务条款，自行承担使用风险。

## License

MIT（界面致谢见上）
