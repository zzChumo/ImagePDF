<p align="center"><img width="40%" src="https://zzcm.fun/Image_1797870751224_759.png"></p>

<h1 align="center">ImagePDF</h1>

<p align="center">一款简单、开源、完全在本地运行的 Android PDF 图片提取工具：通过系统文件管理器选择本地 `.pdf` 文件，将其中的图片批量导出到系统图片目录 `Pictures/ImagePDF`。</p>
  
<p align="center">
  <a href="https://kotlinlang.org/" target="_blank">
    <img src="https://img.shields.io/badge/Kotlin-7f52ff.svg?logo=kotlin&logoColor=white&style=for-the-badge" alt="Kotlin"/>
  </a>
  <a href="https://developer.android.com/" target="_blank">
    <img src="https://img.shields.io/badge/Android-34a853?logo=android&logoColor=white&style=for-the-badge" alt="Android"/>
  </a>
  <a href="https://opensource.org/licenses/MIT" target="_blank">
    <img src="https://img.shields.io/badge/License-MIT-green.svg?style=for-the-badge" alt="MIT License">
  </a>
</p>

---

本项目为Gitee [shanghai-zero_0/pdf-image-extractor](https://gitee.com/shanghai-zero_0/pdf-image-extractor)的下游分支，感谢原作者的分享与贡献。

- **upstream**：[gitee.com/shanghai-zero_0/pdf-image-extractor](https://gitee.com/shanghai-zero_0/pdf-image-extractor)
- **开源许可**：[MIT License](./LICENSE)

## 功能

- 点击「选择文件」呼出系统文件管理器，支持单选或多选 `.pdf` 文件，非 `.pdf` 文件不可被选中。
- 采用标准 Material Design 3 组件（`TopAppBar`、Filled `Button` / `FilledTonalButton` / Filled `TextField` / Filled `Card`）与 Material You 动态取色（Android 12+）。
- 支持带打开密码的 PDF；没有密码时密码框留空即可。
- 每个页面有多张图片时，自动按顺序编号。
- 没有非透明蒙版的 RGB / 灰度 JPEG 图片直接保存原始字节，**不二次压缩**。
- 其他图像格式（或含透明通道 / SMask 的图像）自动导出为 PNG。
- 同一 PDF 中重复引用的同一张图片 XObject 只导出一次（包括嵌套 Form XObject 中的图像）。
- 没有嵌入图片的页面按整页渲染为 PNG，避免漏页。
- 某个 PDF 密码错误或损坏时给出提示，并继续处理其他 PDF。
- 支持中途取消提取；界面显示操作说明、执行日志、进度条与结果弹窗。
- 全程本机处理，不上传文件、不需要联网（`AndroidManifest.xml` 无网络权限）。

## 环境与技术栈

- **应用名称**：`ImagePDF`（使用 Android 默认应用图标）
- **包名 / Application ID**：`app.ImagePDF`
- **SDK**：`minSdk = 29`（Android 10）、`targetSdk = 36`（Android 16）、`compileSdk = 36`
- **语言与界面**：Kotlin 2.0.21 + Jetpack Compose + Material Design 3
- **PDF 解析与输出**：`com.tom-roush:pdfbox-android:2.0.27.0` + `io.github.michaldvorak-gemalto:jp2-android:1.0.5`（支持 JPEG 2000 / `JPXDecode`）+ `MediaStore`（写入 `Pictures/ImagePDF`，无需额外存储权限）

## 使用方法

1. 打开 `ImagePDF`，点击「选择文件」，在系统文件管理器中选取一个或多个 `.pdf` 文件。
2. 在「文档密码」输入框中输入密码；未加密文档保持留空。
3. 点击「开始提取」，图片将导出至系统 `Pictures/ImagePDF` 目录。
4. 提取完成后可点击「打开输出文件夹」跳转查看，或在系统「文件」/「相册」中查看。

## 输出规则

文件名格式：

```text
<PDF 文件名>_p<页码>_<序号>.<格式>
```

例如：

```text
示例文档_p0001_01.jpg
示例文档_p0001_02.png
示例文档_p0002_render.png
```

- 页码从 1 开始，固定 4 位；同一页内序号从 1 开始。
- 没有嵌入图片的页面会保存为 `<PDF 文件名>_p<页码>_render.png`。
- 重复运行会覆盖 `Pictures/ImagePDF` 中同名的输出文件，不会删除该目录中的其他文件。
- 原 PDF 文件不会被修改。

## 构建与测试

```bash
# 运行单元测试
./gradlew testDebugUnitTest

# 代码静态检查
./gradlew lintDebug

# 构建 Debug APK
./gradlew assembleDebug

# 构建 Release APK（可通过环境变量 ANDROID_KEYSTORE_PASSWORD 提供签名密码）
./gradlew assembleRelease
```

构建产物位于：
- Debug APK：`app/build/outputs/apk/debug/app-debug.apk`
- Release APK：`app/build/outputs/apk/release/app-release.apk`

## 项目结构

```text
ImagePDF/
├─ app/
│  ├─ build.gradle.kts
│  ├─ proguard-rules.pro
│  └─ src/
│     ├─ main/
│     │  ├─ AndroidManifest.xml
│     │  ├─ java/app/ImagePDF/
│     │  │  ├─ ImagePdfApplication.kt
│     │  │  ├─ MainActivity.kt
│     │  │  ├─ extractor/
│     │  │  │  ├─ FilenameUtils.kt
│     │  │  │  ├─ OutputStorage.kt
│     │  │  │  ├─ PdfImageExtractor.kt
│     │  │  │  └─ PdfPickerContract.kt
│     │  │  ├─ ui/
│     │  │  │  ├─ MainScreen.kt
│     │  │  │  └─ theme/Theme.kt
│     │  │  └─ vm/MainViewModel.kt
│     │  └─ res/values/
│     │     ├─ strings.xml
│     │     └─ themes.xml
│     └─ test/java/app/ImagePDF/
│        └─ FilenameUtilsTest.kt
├─ gradle/
│  ├─ libs.versions.toml
│  └─ wrapper/
├─ build.gradle.kts
├─ gradle.properties
├─ gradlew
├─ gradlew.bat
├─ settings.gradle.kts
├─ LICENSE
└─ README.md
```

## 开源许可

本项目使用 [MIT License](./LICENSE) 开源，任何人都可以免费使用、复制、修改、合并、发布、分发、再许可和/或销售本软件的副本。
