# 从源码构建 Manga Translator · Build from source

[中文首页](./README.md) · [English](./README_EN.md) · [Português](./README_PT_BR.md) · [Русский](./README_RU.md)

## 环境 · Requirements

在 Android Studio 打开仓库根目录。用 SDK Manager 安装下表组件，通过 `ANDROID_HOME` 或 `local.properties` 中的 `sdk.dir` 指定 SDK 路径。

Open the repository root in Android Studio. Install the SDK components below with SDK Manager. Set `ANDROID_HOME` or specify `sdk.dir` in `local.properties`.

| 工具 · Tool | 版本 · Version |
| --- | --- |
| JDK | 17 |
| Android SDK Platform / Build Tools | 37 / 37.0.0 |
| NDK / CMake | 27.1.12297006 / 3.22.1 |
| Gradle | [Wrapper](./gradle/wrapper/gradle-wrapper.properties) |

## 模型与资源 · Models and assets

先检查 `assets/models/`。文件齐全可直接[构建](#构建与测试--build-and-test)。缺少 OCR 文件时仍可能编译成功，使用相应的本地识别功能时才会报错。

Check `assets/models/` first. If all the files are present, skip to [build and test](#构建与测试--build-and-test). A build can succeed with missing OCR assets and fail when the app tries to use them.

| 相对路径 · Path under `assets/models/` | 用途 · Purpose | 来源与许可 · Source and license |
| --- | --- | --- |
| `detection/mixed-dual-s-e5_float16.tflite` | 气泡与文字分割 · Bubble and text segmentation | [Ultralytics YOLO26s-seg](https://github.com/ultralytics/ultralytics) · [AGPL-3.0](./LICENSE) |
| `typesetting/comic-text-mask.tflite` | 嵌字蒙版 · Text mask for typesetting | TareHimself · [MIT](./assets/models/typesetting/LICENSE) |
| `detection/ppocrv6_small_det_640_fp32.tflite` | 文字行检测 · Line detection | [PP-OCRv6 LiteRT][pp] · Apache-2.0 |
| `ocr/ppocrv6_small_rec_{320,640,960}_fp32.tflite` + `ocr/characters.json` | 通用识别，三个宽度 · General OCR, all three widths | [PP-OCRv6 LiteRT][pp] · Apache-2.0 |
| `ocr/korean_PP-OCRv5_mobile_rec.onnx` + `ocr/korean_PP-OCRv5_mobile_rec_dict.txt` | 韩文识别 · Korean OCR | [PaddleOCR][kr] · Apache-2.0 |

[pp]: https://huggingface.co/litert-community/PP-OCRv6-Small-LiteRT
[kr]: https://huggingface.co/PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx

分割模型 · Segmentation model (1472 × 1472, FP16) SHA-256

`d030134cb00fb178a6433a8f2cfe5680c0bf34365ec64e0f6e5d0f28ec252c76`

### 补齐 OCR 文件 · Download missing OCR files

> 下载源跟随上游 `main` 分支。韩文 ONNX 文件可能与本地版本不同。需要复现指定构建时，请使用对应的模型版本。
>
> Downloads follow the upstream `main` branch. The Korean ONNX file may differ from a local copy. Use the matching model revision to reproduce a particular build.

可从表中的上游链接手动下载，或在仓库根目录用 Python 3 运行下面的脚本。脚本只补缺失文件。韩文模型取自 `inference.onnx`，字典按 `inference.yml` 的 `PostProcess.character_dict` 原序逐行写入。仅生成字典需要 PyYAML（`python -m pip install PyYAML`）。

Download from the upstream links above or run this Python 3 script from the repository root. It skips existing files, renames the Korean `inference.onnx` and writes one dictionary entry per line in the original order. Generating the dictionary requires PyYAML (`python -m pip install PyYAML`).

```python
from pathlib import Path
from urllib.request import urlopen

root = Path("assets/models")
pp = "https://huggingface.co/litert-community/PP-OCRv6-Small-LiteRT/resolve/main/"
kr = "https://huggingface.co/PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx/resolve/main/"

def download(url, path):
    if path.exists():
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    with urlopen(url, timeout=120) as response:
        data = response.read()
    path.write_bytes(data)

det = "ppocrv6_small_det_640_fp32.tflite"
download(pp + det, root / "detection" / det)
for width in (320, 640, 960):
    name = f"ppocrv6_small_rec_{width}_fp32.tflite"
    download(pp + name, root / "ocr" / name)
download(pp + "characters.json", root / "ocr/characters.json")
download(kr + "inference.onnx", root / "ocr/korean_PP-OCRv5_mobile_rec.onnx")
dictionary = root / "ocr/korean_PP-OCRv5_mobile_rec_dict.txt"
if not dictionary.exists():
    import yaml
    with urlopen(kr + "inference.yml", timeout=60) as response:
        entries = yaml.safe_load(response)["PostProcess"]["character_dict"]
    if len(entries) != 11945:
        raise ValueError("Check the upstream Korean dictionary version")
    dictionary.write_bytes(("\n".join(entries) + "\n").encode("utf-8"))
```

## 模拟器验收 · Emulator demo

Windows 上运行 `.\scripts\prepare-emulator.ps1`，自动准备 Qingxu_API_35、x86_64 调试包、本地模拟 API 和三本样书。加 `-Verify` 可自动验证新图检测、OCR、文字翻译和结果回读。环境要求和验收步骤见[模拟器回归测试](./dev_doc/模拟器回归测试.md)。

On Windows, run `.\scripts\prepare-emulator.ps1` to prepare the Qingxu_API_35 emulator with a debug-only x86_64 build, a local text API and three sample books. Add `-Verify` to test detection, OCR, translation and saved results. Regular ARM64 builds are unchanged.

## 构建与测试 · Build and test

在仓库根目录使用 Gradle Wrapper，按需选择命令。原生推理和 OpenCV 修补需在 Android 7.0 及以上的 `arm64-v8a` 真机验证。

Run the Gradle Wrapper from the repository root. Choose the task you need. Verify native inference and OpenCV inpainting on a physical `arm64-v8a` device running Android 7.0 or later.

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:compileDebugKotlin
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:lint
.\gradlew.bat :app:assembleRelease
```

| 产物 · Output | 目录 · Directory |
| --- | --- |
| Debug APK | `app/build/outputs/apk/debug/` |
| Release APK | `app/build/outputs/apk/release/` |
| 测试与检查报告 · Test and lint reports | `app/build/reports/` |

发布签名需要以下四项 Gradle 属性，缺少任一项时生成未签名的 Release APK。

Release signing requires all four Gradle properties. If any is missing, the release APK is unsigned.

`STORE_FILE` · `STORE_PASSWORD` · `KEY_ALIAS` · `KEY_PASSWORD`

[模块配置 · Modules](./settings.gradle.kts) · [插件 · Plugins](./build.gradle.kts) · [应用配置与依赖 · App and dependencies](./app/build.gradle.kts) · [提示词 · Prompts](./assets/prompts/)
