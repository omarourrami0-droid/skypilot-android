<p align="center"><img src="../../assets/banner.png" alt="SkyPilot：你说话，它来点" width="100%" /></p>

<p align="center"><a href="../../README.md">English</a> · <b>简体中文</b> · <a href="README.es.md">Español</a> · <a href="README.fr.md">Français</a> · <a href="README.ar.md">العربية</a></p>

**对安卓手机说话，它替你点击。** SkyPilot 能听懂你的话、看到你的屏幕，并直接在你已有的应用里操作。免费、开源。不需要电脑、不需要 root、不需要注册账号，一个免费的 Gemini 密钥就能开始。

> *告诉 Mina 我会晚到十分钟。*
> 
> *每个工作日八点，给我读通知。*
> 
> *在 YouTube 上找到那首歌并播放。*

<p align="center"><a href="https://github.com/omarourrami0-droid/skypilot-android/releases/latest/download/SkyPilot-film.mp4"><img src="../../assets/film.gif" alt="" width="86%" /><br /><sub>观看完整影片（英文，84 秒）</sub></a></p>

## 使用前请了解

- **它使用安卓的无障碍权限。** 这是很高的权限：它可以读取屏幕并点击按钮。
- **会话进行时，你的屏幕和语音只发送给你选择的 AI 服务商。** SkyPilot 没有自己的服务器。
- **免费密钥有限额。** Google 对 Gemini Live 1 免费层每天约允许 20 次请求，用完后 SkyPilot 会提示并停止；你可以在设置中改选 Gemini 4 Live。
- **从浏览器安装时，Play Protect 会拦截这类应用。** [解决方法见这里](../../README.md#install)。

## 它能做什么

- 完成任务，检查最终屏幕，然后停下。
- 发送或拨打之前会先询问，并显示真实的姓名和号码。
- 录下每个任务。影片只保存在你的手机上，银行类应用从不录制。
- 按时间或在收到通知时重复执行任务。
- 说“停止”，或者自己接手操作，再让它继续。
- 可使用 Gemini、OpenAI、Claude、OpenRouter，或你自己的电脑（Ollama、LM Studio、vLLM）。

## 安装

1. 从[最新版本](https://github.com/omarourrami0-droid/skypilot-android/releases/latest)下载 APK，或使用 [Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/omarourrami0-droid/skypilot-android)。
2. 在 [Google AI Studio](https://aistudio.google.com/apikey) 创建免费密钥。
3. 打开 SkyPilot，它会引导你完成第一个任务。

[完整文档（英文）](../../README.md) · [MIT](../../LICENSE)
