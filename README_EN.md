[中文](./README.md) | English | [Português (Brasil)](./README_PT_BR.md) | [Русский](./README_RU.md)

# Manga Translator

Translate and read manga on Android. Process chapters or entire collections, flip through pages or scroll through webtoons, and use a floating window to translate other apps.

**Requires Android 7.0 or later on ARM64 (`arm64-v8a`) and access to a translation API.** Text recognition can run on your device. Your chosen AI service handles translation.

[Download APK](https://github.com/jedzqer/manga-translator-android/releases) · [User guide](./Tutorial/Tutorial_EN.md) · [Build from source](./BUILD.md)

| Original | Translated |
| --- | --- |
| ![Original](./Tutorial/FirePunch.webp) | ![Translated](./Tutorial/translated.webp) |

## Quick Start

1. Open Settings → **AI configuration**. Save the provider’s API format, URL and key, then add a model. Select your main model under **Choose translation models**. The app supports OpenAI-compatible Chat, OpenAI Responses and Gemini.
2. Set **Translation target language**. Import images, a folder or CBZ, ZIP or PDF files into the library. Check page order and choose the source language in the folder.
3. Tap **Translate** and try a few pages. Move bubbles or add missed text in the reader. Tap **Typeset folder** to match the original lettering colors in both the reader and exported pages.

## Choosing a Translation Mode

| Goal | Settings | What goes to the model |
| --- | --- | --- |
| Try a few pages with minimal image costs | Standard translation, local OCR, supplementation off | Recognized text and translation context |
| Read difficult lettering | AI OCR supplementation or full API OCR | Images of selected regions or all text regions for OCR, then text for translation |
| Use visual clues | Direct VL translation with a vision model | Numbered regions on the full page or isolated against white |
| Keep names and story context consistent | Full-text fast translation | OCR text, a glossary and a rolling synopsis. The first batch takes longer. This mode excludes VL. |

For Russian originals, use API OCR or VL. See [cost and quality](./Tutorial/Tutorial_EN.md#translation-options-cost-and-quality), [fonts and style](./Tutorial/Tutorial_EN.md#reading-appearance-and-translation-style), [floating translation](./Tutorial/Tutorial_EN.md#floating-window-translation) and [custom prompts](./Tutorial/Tutorial_EN.md#custom-prompts).

## Fully Offline Edition

If you prefer not to set up an AI service and want translation to stay entirely on the device, try [LongMaoManga](https://github.com/94486/longmaomanga), a community-maintained offline fork of this project. It runs local models (PP-OCRv6 + VoxNexus-MT-0.6B) for detection, OCR, translation and typesetting, requests no network permission, and keeps the library, floating translation and typeset folder. Online AI translation, direct VL translation and custom prompts are not included. It is also released under AGPL-3.0 and maintained by [94486](https://github.com/94486).

## Language Support

- **Source** is set per folder or when starting floating translation. Choose Japanese, English, Korean, Simplified or Traditional Chinese, mixed Chinese and English, French, Spanish, Portuguese, German, Italian or Russian.
- **Target** accepts any language your model supports. Specify a region for local usage, such as Brazilian Portuguese. Chinese translations also support horizontal or vertical layout preferences.
- **Interface** language is independent. Choose Simplified or Traditional Chinese, English, Brazilian Portuguese or Russian.

## FAQ

| Problem | What to try |
| --- | --- |
| Connection fails or the model is missing | [Check the format, URL and model ID](./Tutorial/Tutorial_EN.md#2-configure-an-api). Include `/v1` if required. On Android 17 or later, grant local network permission for LAN servers. |
| Rate limits, timeouts or truncated output | [Reduce concurrency or pages per request](./Tutorial/Tutorial_EN.md#ai-request-settings) and check model context limits. |
| Changing settings leaves translations unchanged | Saved translations persist. Long-press an image, select the pages to replace and tap **Retranslate**. |
| Android stopped the app | Start the task again. The app skips completed pages and fills missing bubbles on partial pages. |
| The overlay blocks taps | Use the configured clear gesture or switch to translucent mode. |

## Data and Backups

V4 installs alongside the old app with separate data. Export a backup in the old app’s settings and import it in V4. To transfer API keys, include settings and select the plain-text API key option.

[Export a backup](./Tutorial/Tutorial_EN.md#library-management-export-and-backups) before uninstalling or moving devices. The app stores translations in a private SQLite database. A library backup includes translations and reading progress. Settings backups include models and custom fonts. API keys are excluded by default. If you include them, anyone with the ZIP can read them in plain text.

<a id="models-and-assets"></a>

## Build from Source

See the [build guide](./BUILD.md) for prerequisites, [model downloads](./BUILD.md#模型与资源--models-and-assets), Gradle tasks and signing.

## Acknowledgements

Thanks to [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR), [LiteRT Community](https://huggingface.co/litert-community), [Ultralytics](https://github.com/ultralytics/ultralytics), TareHimself and everyone who contributes to or uses the app.

## License

The source code and bundled segmentation model `mixed-dual-s-e5_float16.tflite` are released under [AGPL-3.0](./LICENSE), Copyright (C) 2026 jedzqer. If you distribute a modified version or offer the app as a network service, provide the complete corresponding source under AGPL-3.0. The model was trained with Ultralytics YOLO26s-seg. Commercial or closed-source use requires an Ultralytics Enterprise License. See [other model licenses](./BUILD.md#模型与资源--models-and-assets).

[Third-party notices](./THIRD_PARTY_NOTICES.md)

## Community

[Discord server](https://discord.gg/qxfC2kqfr)

[![Star History Chart](https://api.star-history.com/svg?repos=jedzqer/manga-translator-android&type=date&legend=top-left)](https://www.star-history.com/#jedzqer/manga-translator-android&type=date&legend=top-left)
