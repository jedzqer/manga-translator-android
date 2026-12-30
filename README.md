中文 | [English](./README_EN.md) | [Português (Brasil)](./README_PT_BR.md) | [Русский](./README_RU.md)

# Manga Translator

在 Android 上翻译和阅读漫画。可以一次翻译整章或合集，横向翻页、连续滚动看条漫，也可以用悬浮窗翻译其他应用里的画面。

**需要 Android 7.0 及以上的 ARM64 设备（`arm64-v8a`），并自备翻译 API。** 文字识别可以在本机完成，翻译由你选择的 AI 服务处理。

[下载 APK](https://github.com/jedzqer/manga-translator-android/releases) · [使用教程](./Tutorial/简中教程.md) · [从源码构建](./BUILD.md)

| 原图 | 翻译结果 |
| --- | --- |
| ![原图](./Tutorial/FirePunch.webp) | ![翻译结果](./Tutorial/translated.webp) |

## 快速使用

1. 在设置 → **AI 配置** 保存供应商的接口格式、地址和密钥，添加模型。在 **设置当前翻译主 AI** 中选定主模型。支持 OpenAI 兼容 Chat、OpenAI Responses 和 Gemini。
2. 填写 **翻译目标语言**，在漫画库导入图片、文件夹、CBZ/ZIP、CBR/RAR、CB7/7z 或 PDF。也可以从相册分享图片到漫画库。核对页序，在文件夹里选择原文语言。
3. 打开漫画文件夹，点 **一键翻译**。翻译后可在阅读器里调整气泡，或在章节文件夹点 **一键嵌字**。阅读和导出共用嵌字效果。

尚未配置供应商时，首次从桌面打开应用会询问是否进入设置向导。在 **AI 配置** 中可选中模型并测试短句翻译，测试会访问供应商，可能计费。

在 **设置当前翻译主 AI** 中可分别为文字、VL 和 API OCR 选择 **漫画库备用模型**。备用模型默认关闭。切换会将相应内容发给其他模型，占用原有重试次数。发送图片前请核对所有目的地。[了解备用模型与费用](./Tutorial/简中教程.md#漫画库备用模型)

## 翻译方式怎么选

| 需求 | 选择 | 发给模型的内容 |
| --- | --- | --- |
| 减少图片上传 | 普通翻译，开启本地 OCR、关闭补充 | 识别出的文字和翻译上下文 |
| 难认的字较多 | 开启 AI OCR 补充，或用 API OCR 识别全部区域 | 待识别区域的图片，再发送文字翻译 |
| 需要参考人物动作和画面 | VL 整页直译，使用支持图片的模型 | 带编号的完整画面，或仅保留气泡和文字的图片 |
| 跨页统一人名、跟进剧情 | 全文速译 | OCR 后的文字、累计译名和剧情概览。首批等待较久，不能同时使用 VL |

俄文原稿需用 API OCR 或 VL。更多设置见[费用与效果](./Tutorial/简中教程.md#翻译方案的费用与效果)、[文风和字体](./Tutorial/简中教程.md#阅读外观与翻译文风)、[悬浮窗翻译](./Tutorial/简中教程.md#悬浮窗翻译)和[自定义提示词](./Tutorial/简中教程.md#自定义提示词)。

## 完全离线版

如果不想配置 AI 服务、希望全程在设备上翻译，可以试试社区维护的离线分支 [龙猫漫画（LongMaoManga）](https://github.com/94486/longmaomanga)。它用本地模型（PP-OCRv6 + VoxNexus-MT-0.6B）完成检测、OCR、翻译和嵌字，应用不申请网络权限，保留漫画库、悬浮翻译和一键嵌字；不包含在线 AI 翻译、VL 整页直译和自定义提示词。同样按 AGPL-3.0 发布，由 [94486](https://github.com/94486) 维护。

## 语言支持

- **原文**按文件夹选择，支持日、英、韩、简中、繁中、中英混合、法、西、葡、德、意、俄。悬浮窗启动时单独选择。
- **译文**可自由填写，建议写明地区或变体，如「巴西葡萄牙语」。实际效果取决于模型。简繁中文译文可设置横排或竖排偏好。
- **界面**支持简体中文、繁体中文、英语、巴西葡萄牙语和俄语，可独立于译文设置。

## 常见问题

| 遇到的问题 | 处理方法 |
| --- | --- |
| 连接失败或找不到模型 | [核对接口格式、地址和模型 ID](./Tutorial/简中教程.md#2-配置-api)。服务商要求的 `/v1` 需自行填写。Android 17 及以上连接局域网还需授权。 |
| 限流、超时或响应截断 | [降低并发数或合并页数](./Tutorial/简中教程.md#ai-请求设置)，检查模型上下文上限。 |
| 换语言、文风或模型后译文没变 | 已有译文会保留。长按图片，选中需要替换的页面，再点「重译」。 |
| 应用被系统结束 | 手动重新发起任务。已完成的页面会跳过，部分完成的页面只补缺失气泡。 |
| 悬浮窗挡住触摸 | 用清屏手势移除气泡，或改用半透明穿透模式。 |

## 数据与备份

V4 与旧版可同时安装，数据各自独立。请在旧版设置中导出备份，再到 V4 导入。需要带上 API 密钥时，导出软件配置并勾选「包含 API 密钥（明文）」。

换机或卸载前，在设置里[导出漫画与设置](./Tutorial/简中教程.md#漫画库管理导出与备份)。V4 将译文保存在应用私有的 SQLite 数据库中。仅复制漫画目录会遗漏新译文和校对，请使用应用备份，包含漫画和阅读进度。支持导入 v2、v3 和 v4 备份。配置备份默认不含 API 密钥，换机后需重新填写。**勾选包含密钥会把明文密钥写进 ZIP**，请妥善保管。本机密钥由 Android Keystore 和 AES-GCM 保护。

<a id="模型与资源"></a>

## 从源码构建

[构建指南](./BUILD.md)列出了开发环境、模型文件、下载命令和签名配置。

## 致谢

感谢 [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR)、[LiteRT Community](https://huggingface.co/litert-community)、[Ultralytics](https://github.com/ultralytics/ultralytics)、TareHimself 以及所有贡献者和用户。

## 许可证

源码和随附的分割模型 `mixed-dual-s-e5_float16.tflite` 按 [AGPL-3.0](./LICENSE) 发布，Copyright (C) 2026 jedzqer。分发修改版或通过网络向他人提供本应用服务时，需按 AGPL-3.0 提供对应的完整源码。分割模型基于 Ultralytics YOLO26s-seg 训练，闭源或商业使用需向 Ultralytics 取得企业许可。其他模型见[模型与许可清单](./BUILD.md#模型与资源--models-and-assets)。

[第三方软件与模型声明](./THIRD_PARTY_NOTICES.md)

## 交流

QQ群 **1080302768** · [Discord](https://discord.gg/qxfC2kqfr)

[![Star History Chart](https://api.star-history.com/svg?repos=jedzqer/manga-translator-android&type=date&legend=top-left)](https://www.star-history.com/#jedzqer/manga-translator-android&type=date&legend=top-left)
