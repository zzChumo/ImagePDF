# PDF 图片提取器

一款简单、开源、完全在本地运行的 Windows PDF 图片提取工具：把程序所在文件夹里的所有 PDF 中的图片，批量导出到 `imageoutput` 文件夹。

![程序界面](docs/screenshot.png)

## 下载

- **源码仓库**：[gitee.com/shanghai-zero_0/pdf-image-extractor](https://gitee.com/shanghai-zero_0/pdf-image-extractor)
- **开源许可**：[MIT License](./LICENSE)
- **成品程序（Windows 10/11 x64）**：`PDF图片提取器.exe`，单文件程序，不需要安装 Python 或其他运行库。把 exe 和需要处理的 PDF 放在同一个文件夹，双击打开即可。

获取成品程序有两种方式：

**方式一：已登录 Gitee（或直接 `git clone`）**

直接下载或使用仓库根目录的 [`PDF图片提取器.exe`](./PDF图片提取器.exe)。SHA-256：

```text
816D2EE8C69F2900DE5F6EB572B4643FC9AEE85980C242A70446A23C1263E6EE
```

**方式二：未登录 Gitee 的免登录分卷下载**

Gitee 对超过 10 MB 的仓库原始文件要求登录后才能下载。为了让人在未登录时也能拿到程序，仓库把同一个 exe 切成了 5 个分卷（单个最大 8,000,000 字节）。把下面 6 个文件下载到同一个文件夹：

1. [`PDF图片提取器.exe.part01`](./release/PDF图片提取器.exe.part01)
2. [`PDF图片提取器.exe.part02`](./release/PDF图片提取器.exe.part02)
3. [`PDF图片提取器.exe.part03`](./release/PDF图片提取器.exe.part03)
4. [`PDF图片提取器.exe.part04`](./release/PDF图片提取器.exe.part04)
5. [`PDF图片提取器.exe.part05`](./release/PDF图片提取器.exe.part05)
6. [`merge-exe.bat`](./release/merge-exe.bat)

双击 `merge-exe.bat`，脚本会合并 5 个分卷并自动校验 SHA-256（需 Windows 自带的 `certutil`），校验通过后生成 `PDF图片提取器.exe`。最后把生成的 exe 移到存放 PDF 的文件夹即可使用。

源码也可以在不登录的情况下用 `git clone https://gitee.com/shanghai-zero_0/pdf-image-extractor.git` 获取，或直接在仓库页面下载 ZIP。

## 功能

- 自动扫描 exe 所在文件夹里的全部 PDF（任意数量、不递归子文件夹）。
- 支持带打开密码的 PDF；没有密码时密码框留空即可。
- 每个页面有多张图片时，自动按顺序编号。
- 没有透明蒙版的 JPEG / PNG 直接保存原始字节，**不二次压缩**。
- CMYK、JPEG 2000、JBIG2 等格式自动转换为 PNG。
- 带真实透明区域的图像会合并 SMask 后保存为 RGBA PNG。
- 同一 PDF 中重复引用的同一张图片只导出一次。
- 没有嵌入图片的页面按整页渲染为 PNG，避免漏页。
- 某个 PDF 密码错误或损坏时给出提示，并继续处理其他 PDF。
- 支持取消提取；窗口内显示使用教程、实时日志、进度条和汇总结果。
- 全程本机处理，不上传文件、不需要联网。

## 使用方法

1. 把 `PDF图片提取器.exe` 和需要处理的 PDF 放进同一个文件夹。
2. 双击打开程序，窗口顶部会显示简短的「使用教程」。
3. 输入 PDF 密码；没有密码直接留空。
4. 点击「开始提取」，或者直接在密码框里按回车。
5. 图片保存在同目录的 `imageoutput` 文件夹里，可点击「打开输出文件夹」查看。

以后新增 PDF 时，点击窗口右上角的「重新扫描」即可。窗口会在启动时和每次开始提取前重新扫描同目录的 PDF。

## 输出规则

文件名格式：

```text
<PDF 文件名>_p<页码>_<序号>.<格式>
```

例如：

```text
示例文档_p0001_01.jpg
示例文档_p0001_02.png
示例文档_p0002_01.jpg
```

- 页码从 1 开始，固定 4 位；同一页内序号从 1 开始。
- 没有嵌入图片的页面会保存为 `<PDF 文件名>_p<页码>_render.png`。
- 重复运行会覆盖 `imageoutput` 中同名的输出文件，不会删除该文件夹中的其他文件。
- 原 PDF 文件不会被修改。

## 命令行模式

exe 和源码都支持命令行模式，便于批处理：

```powershell
.\PDF图片提取器.exe --cli --password "你的密码" --report "report.json"
```

- 仍然只处理 exe 所在文件夹里的 PDF，输出到同目录的 `imageoutput`。
- `--password` 可省略，表示密码留空。
- `--report` 可省略；指定后会写入 JSON 报告，包含成功数量、失败原因和运行日志。
- 全部成功时退出码为 `0`，存在失败项或取消时为 `1`。

## 从源码运行

环境：Windows，Python 3.10+（项目在 Python 3.12 上开发与测试）。

```powershell
git clone https://gitee.com/shanghai-zero_0/pdf-image-extractor.git
cd pdf-image-extractor
python -m pip install -r requirements.txt
python pdf_image_extractor.py
```

源码运行时的行为与 exe 完全一致，同样只扫描脚本所在目录。

## 构建 Windows 单文件 EXE

```powershell
python -m pip install -r requirements-build.txt
python make_icon.py
python -m PyInstaller --noconfirm --clean --distpath .\dist --workpath .\build .\pdf_image_extractor.spec
```

产物位于 `dist\PDF图片提取器.exe`。构建依赖 PyInstaller 6.x、PyMuPDF 1.28.x 和 Pillow。

## 运行测试

```powershell
python -m pip install -r requirements-build.txt
python -m unittest discover -s tests -v
```

测试会即时生成包含透明 PNG、普通 JPEG、仅矢量页面和 AES-256 加密页面的合成 PDF，不依赖任何外部样本文件，覆盖：

- 图片提取与原始 JPEG / 透明 PNG 保存；
- 无图片页面渲染兜底；
- 正确密码、错误密码和空白密码；
- 页间取消提取；
- 空 PDF 列表和文件名清理。

## 项目结构

```text
pdf-image-extractor/
├─ PDF图片提取器.exe        # Windows x64 单文件成品
├─ pdf_image_extractor.py   # 完整源码：提取引擎 + Tkinter GUI + 命令行模式
├─ pdf_image_extractor.spec # PyInstaller 打包配置
├─ version_info.txt         # Windows 版本信息
├─ make_icon.py             # 生成多尺寸应用图标
├─ assets/app.ico           # 应用图标
├─ docs/screenshot.png      # 界面截图
├─ release/                 # 免登录分卷（5 个 .part 文件）与 merge-exe.bat
├─ tests/test_extractor.py  # 自动化测试
├─ requirements.txt         # 运行依赖
├─ requirements-build.txt   # 构建与测试依赖
├─ LICENSE                  # MIT 许可证
└─ README.md
```

## 常见问题

**没有找到 PDF？**  
确认 PDF 和 exe 在同一个文件夹（不是子文件夹），然后点击「重新扫描」。

**提示密码不正确？**  
确认输入的是 PDF 的打开密码。留空只适用于没有密码的 PDF。程序不会保存密码。

**为什么有的页面多出 `_render.png`？**  
该页面没有可提取的嵌入图片（例如纯文字或矢量页）。程序会按页面渲染一份 PNG，避免漏页。

**会联网吗？**  
不会。程序只读写本机文件；没有网络请求、统计或自动更新。

## 开源许可

本项目使用 [MIT License](./LICENSE) 开源，任何人都可以免费使用、复制、修改、合并、发布、分发、再许可和/或销售本软件的副本。
