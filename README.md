# 静读 · 安卓极简阅读器

Java + Android 原生 View 实现的本地 TXT 阅读器。当前版本为 **0.9.0：水晶玻璃阅读菜单与统一子页**，源码已同步至 `main`。

## 下载 0.9.0

**[直接下载 0.9.0 APK](https://github.com/lishangyin2008/android-minimal-reader/raw/refs/heads/main/artifacts/quiet-reader-0.9.0-debug.apk)**

- 要求 **Android 13 / API 33 及以上**，`versionCode 14`。
- 调试签名体验包，大小 2,847,819 字节（约 2.72 MiB）。下载后在安卓设备上打开 APK 安装。
- 如果直链无法打开，进入 [APK 文件页](artifacts/quiet-reader-0.9.0-debug.apk)，点击右上角 **Download raw file / 下载原始文件**；私有仓库需要先登录有访问权限的 GitHub 账号。
- SHA-256：`DA7203CCB72DFD7B541F9CB4C46C5366AB99FEA92850341C78B4E979065C8F17`。
- 旧包与版本差异见 [版本归档](docs/版本归档.md)。安装包保存在仓库 `artifacts/`，目前未创建 GitHub Release 页面。

## 当前功能

- **双模式书架**：立体书架支持惯性滑动、居中吸附与选书反馈；平面书架支持多排封面、上下滚动及模式记忆。
- **本地 TXT 导入**：通过系统文件选择器导入，复制到应用私有目录，以内容哈希去重；每本书独立保存阅读位置。
- **分页阅读**：左右点击或滑动翻页，宽横屏支持双栏；阅读时隐藏系统栏，轻点中央打开阅读菜单。
- **水晶玻璃浮层**：折射外缘、双层边光、触摸高光与不透明乳白内芯；支持浅深材质、入场回弹和页面高度过渡。
- **完整阅读菜单**：目录、书签、排版、主题及跳转进度共用同一浮层，系统返回逐层返回；阅读子页已替换原生弹窗。
- **排版与主题**：字号、行间距、左右留白可调整并预览；主题支持跟随系统、明亮、暗色和暖纸，配置持久保存。
- **书签**：添加当前位置、跳转与删除，每本书最多 200 个。
- 内置原有示例书与 11 本原创短篇/随笔。封面由原生绘制代码生成。

EPUB/PDF、全文搜索、文字选择、高亮与阅读统计仍属后续规划；当前版本尚未完成真机视觉、着色器运行、帧率及生命周期验收。

## 验证情况

0.9.0 Debug / Release 构建成功，Debug APK 签名验证通过；Debug Lint 为 **0 错误、18 警告**。本轮 TXT 解析 78 项、章节索引与样书检查 56 项通过。既有书架和手势检查记录见 [当前进度](docs/当前进度.md)。APK 大小不代表安装占用或实际性能。

## 构建

需要 JDK 17、Android SDK Platform 35、Build Tools 35.0.0；Gradle Wrapper 8.9，Android Gradle Plugin 8.7.3。最低运行系统为 Android 13。

Windows 项目内便携工具链：

```powershell
python scripts/setup_tools.py
powershell -ExecutionPolicy Bypass -File scripts/build.ps1 -Release
powershell -ExecutionPolicy Bypass -File scripts/test_gestures.ps1
powershell -ExecutionPolicy Bypass -File scripts/test_txtbook.ps1
powershell -ExecutionPolicy Bypass -File scripts/test_shelf.ps1
```

工具下载到被 Git 忽略的 `.tools`，不全局安装。已有开发环境也可配置 `JAVA_HOME` 和 `ANDROID_HOME`，执行 `./gradlew :app:assembleDebug :app:lintDebug`（Windows 使用 `gradlew.bat`）。便携环境使用 `scripts/build.ps1` 自动设置项目内工具链；U 盘迁移注意事项见 [AGENTS.md](AGENTS.md)。

Debug 输出为 `app/build/outputs/apk/debug/app-debug.apk`；Release 输出为 `app/build/outputs/apk/release/app-release-unsigned.apk`。Release 尚未配置发行签名。0.9.0 阅读材质使用 AGSL，工程仍包含本地 BlurView 源码模块，来源和许可见 [第三方说明](third_party/README.md)。

## 文档与版本

- [当前进度与验证结果](docs/当前进度.md)
- [0.6–0.9 版本归档及历史 APK](docs/版本归档.md)
- [产品需求](docs/产品需求.md)
- [软件架构](docs/软件架构.md)
- [设计与历史决策](项目设计与进度.md)
- [纸间文库技术调研](docs/纸间文库技术调研.md)

书架几何、投影、姿态权重与滚动物理移植自「轻小说文库 · Wenku8 Flutter」的 `ArchiveFileCarousel`（提交 `3e61714`）；来源和许可证义务见 [NOTICE](NOTICE)。
