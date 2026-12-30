# Manga Translator 第三方软件与模型声明

本项目采用 [AGPL-3.0](./LICENSE)。下列软件、模型及其版权声明适用各自的许可。表中版本来自 [Gradle 配置](./app/build.gradle.kts)。在仓库根目录运行 `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` 可核对发布版解析的版本和传递依赖。Windows 使用 `.\gradlew.bat`。

## 直接运行依赖

| 项目 | 组件和声明版本 | 许可 |
| --- | --- | --- |
| [AndroidX](https://developer.android.com/jetpack/androidx) | core-ktx 1.18.0、appcompat 1.7.1、constraintlayout 2.2.2、activity-ktx 1.13.0、fragment-ktx 1.8.9、lifecycle-runtime-ktx 和 lifecycle-viewmodel-ktx 2.11.0、recyclerview 1.4.0、documentfile 1.1.0、viewpager2 1.1.0 | [Apache-2.0][apache] |
| [Material Components for Android](https://github.com/material-components/material-components-android) | material 1.14.0 | [Apache-2.0][apache] |
| [Kotlin Coroutines](https://github.com/Kotlin/kotlinx.coroutines) | kotlinx-coroutines-android 1.11.0 | [Apache-2.0][apache] |
| [OkHttp](https://github.com/square/okhttp) | okhttp 5.4.0 | [Apache-2.0][apache] |
| [LiteRT](https://github.com/google-ai-edge/LiteRT) | litert 2.2.0 | [Apache-2.0][apache] |
| [ONNX Runtime](https://github.com/microsoft/onnxruntime) | onnxruntime-android 1.28.0 | [MIT](https://github.com/microsoft/onnxruntime/blob/main/LICENSE)，Copyright (c) Microsoft Corporation |
| [libarchive-android](https://github.com/zhanghai/libarchive-android) | library 1.1.7（只读 RAR、7z） | Java/JNI [Apache-2.0][apache]，底层 [libarchive 及其依赖](https://github.com/libarchive/libarchive/blob/master/COPYING) 采用 BSD 等许可，另含 zlib、bzip2、liblzma、LZ4、Zstandard、Mbed TLS |
| [Zip4j](https://github.com/srikanth-lingala/zip4j) | zip4j 2.11.6 | [Apache-2.0][apache] |
| [PDFBox-Android](https://github.com/TomRoush/PdfBox-Android) | pdfbox-android 2.0.27.0 | [Apache-2.0][apache] |
| [OpenCV](https://github.com/opencv/opencv) | opencv 4.12.0 | [Apache-2.0][apache] |
| [AVIF Coder](https://github.com/awxkee/avif-coder) | avif-coder 2.2.1 | [Maven 元数据](https://repo.maven.apache.org/maven2/io/github/awxkee/avif-coder/2.2.1/avif-coder-2.2.1.pom)列出 [Apache-2.0][apache] 和 [BSD-3-Clause](https://opensource.org/license/bsd-3-clause)，与 [2.2.1 源码标签的 MIT 声明](https://github.com/awxkee/avif-coder/blob/2.2.1/LICENSE)不一致，分发前须向上游核实 |

[apache]: ./assets/licenses/opencv-fsr.txt

## 原生代码及编解码库

- [FSR 修补实现](./app/src/main/cpp/fsr/inpainting_fsr.impl.hpp)来自 [OpenCV Contrib 4.12.0 的 xphoto 模块](https://github.com/opencv/opencv_contrib/tree/4.12.0/modules/xphoto/src)，通过 JNI 编入 libtypeset_fsr.so。[出处及 Apache-2.0 全文][apache]随 APK 保存。
- Android NDK 的 libc++_shared.so 使用 [Apache-2.0 WITH LLVM-exception](https://github.com/llvm/llvm-project/blob/main/libcxx/LICENSE.TXT)。
- AVIF Coder 的 arm64-v8a 包除 libcoder.so 外还包含下表中的共享库。各组件分别授权，重新分发前应按实际二进制的上游版本核对版权、专利条款、源码提供及重新链接要求，尤其是 x265 的许可选择。

| 共享库 | 上游许可或条款 |
| --- | --- |
| libaom.so | [AOMedia BSD-2-Clause](https://aomedia.googlesource.com/aom/+/refs/heads/main/LICENSE) 与 [专利条款](https://aomedia.googlesource.com/aom/+/refs/heads/main/PATENTS) |
| libdav1d.so | [dav1d BSD-2-Clause](https://code.videolan.org/videolan/dav1d/-/blob/master/COPYING) |
| libde265.so | [libde265 LGPL-3.0](https://github.com/strukturag/libde265) |
| libheif.so | [libheif LGPL-3.0](https://github.com/strukturag/libheif) |
| libx265.so | [x265 GPL-2.0 或商业许可](https://www.videolan.org/developers/x265.html) |

## 模型与字典

[构建指南](./BUILD.md)列出了模型文件路径、下载来源和字典生成方式。

| 资源 | 来源与许可 |
| --- | --- |
| mixed-dual-s-e5_float16.tflite | 本项目基于 [Ultralytics YOLO26s-seg](https://github.com/ultralytics/ultralytics) 训练的分割模型，按 [AGPL-3.0](./LICENSE) 分发 |
| comic-text-mask.tflite | Copyright (c) 2026 TareHimself，[MIT 全文](./assets/models/typesetting/LICENSE) |
| PP-OCRv6 Small 检测、三种宽度的识别模型及 characters.json | [LiteRT Community / PaddleOCR](https://huggingface.co/litert-community/PP-OCRv6-Small-LiteRT)，[Apache-2.0][apache] |
| 韩文 PP-OCRv5 mobile ONNX 模型和字典 | [PaddlePaddle / PaddleOCR](https://huggingface.co/PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx)，[Apache-2.0][apache] |

分发时还应核对具体版本的传递依赖、随附 NOTICE 文件和版权声明。测试框架及本地构建工具不列入应用依赖。

## ONNX Runtime

~~~text
MIT License

Copyright (c) Microsoft Corporation

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
~~~

## AVIF Coder 2.2.1 源码许可

~~~text
MIT License

Copyright (c) 2023 Radzivon Bartoshyk

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
~~~
