<p align="center">
  <a href="../../README.md">English</a> · <b>简体中文</b> · <a href="README.es.md">Español</a> · <a href="README.fr.md">Français</a> · <a href="README.ar.md">العربية</a>
</p>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="../../assets/skypilot-banner-dark.svg" />
    <source media="(prefers-color-scheme: light)" srcset="../../assets/skypilot-banner-light.svg" />
    <img alt="SkyPilot — 开源 Android 原生 AI 手机智能体" src="../../assets/skypilot-banner-dark.svg" width="100%" />
  </picture>
</p>

# SkyPilot v3.5 — 100% 原生运行于 Android 的开源 AI 手机操控智能体

**SkyPilot** 是一款开源、代码级安全加固的 **Android 原生多模态 AI 手机智能体** —— 无需连接电脑（零 ADB 束缚）、无需云端中转服务器、无厂商锁定。支持 **Google Gemini Live**、**OpenAI Realtime**、**Claude Vision**、**OpenRouter** 以及局域网本地 **Ollama / vLLM**，以自然语音和实时视觉执行 39 项经过校验的手机操作。

<p align="center">
  <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5-Launch-Film.mp4">
    <img src="../../assets/skypilot-demo.gif" alt="SkyPilot v3.5 演示预览" width="88%" />
  </a>
  <br />
  <sub>
    <a href="https://omarourrami0-droid.github.io/skypilot-android/"><b>官方主页</b></a> ·
    <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5.0-android.apk"><b>下载 APK v3.5.0</b></a> ·
    <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5-Explainer-Full.mp4"><b>观看 1分51秒 完整讲解视频</b></a>
  </sub>
</p>

## 核心特性

- **多引擎一键切换（BYOK 或 100% 本地离线）：** 支持 `Gemini Live`（双工语音+视觉）、`OpenAI Realtime`（24kHz WebSocket）、`Claude Vision`、`OpenRouter` 以及本地 `Ollama` / `LM Studio` / `vLLM`。
- **代码级安全堡垒（通过 56/56 单元测试与 0 CodeQL 警报）：**
  - **StrongBox / TEE 硬件密钥库隔离：** API 密钥与解锁凭据独立加密存储，`allowBackup="false"`。
  - **防间接提示词注入（Taint Tracking）：** 读取通知、浏览器、剪贴板或共享文档后自动标记会话污染，外发操作必须人工确认。
  - **同形字欺骗防御（Homoglyph Guard）：** 阻止伪装的支付/发送按钮。
  - **多窗口隐私护盾：** 银行、2FA 验证器、密码管理器及分屏画面自动屏蔽截屏并启用 `FLAG_SECURE`。
  - **1 秒物理长按确认：** 防点击劫持（`filterTouchesWhenObscured`）。
- **0ms 本地即时指令与语音急停：** 手电筒、Wi-Fi、音量、返回与急停口令无需经过云端，本地 0ms 瞬时响应。
- **全锁屏方式支持：** 支持滑动、PIN、密码与 3×3 图案锁屏，受生物识别保护且具备 2 次失败熔断机制。
- **广泛兼容 Android 11–15+：** 仅靠无障碍服务即可运行，可选配合 **Shizuku** 实现 `<25ms` 极速注入，内置三星/小米/OPPO/Vivo/华为/Pixel 兼容性指引。

## 快速开始

1. 前往 [Releases](https://github.com/omarourrami0-droid/skypilot-android/releases) 下载 `SkyPilot-v3.5.0-android.apk` 并对照 `SHA256SUMS.txt` 校验哈希。
2. 打开 **SkyPilot → Settings**，选择 AI 引擎并配置 API Key 或本地 Ollama 地址。
3. 启用 **无障碍服务** 与 **麦克风权限**（可选开启 Shizuku），点击主球体即可开始语音操控。

---
基于 [MIT 协议](../../LICENSE) 开源 · 完整英文文档见 [README.md](../../README.md) · 安全模型见 [SECURITY.md](../../SECURITY.md)。
