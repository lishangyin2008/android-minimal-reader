# 静读 · 安卓极简阅读器

轻量 Android 阅读器。上一版为 **0.9.0**；本分支提供 **1.0.0-beta01** 测试版，从 Java 原生界面渐进迁移到 Kotlin / Compose，实际接入 RikkaUI 与 Miuix，保留 TXT 阅读和 Canvas 立体书架引擎。正式 1.0 尚未发布。

## 1.0 开发中

本分支包含尚未完成真机验收的更新，下面的 0.9.0 下载仍是旧版。**[下载 1.0.0-beta01 测试 APK](https://github.com/lishangyin2008/android-minimal-reader/raw/refs/heads/feature/1.0-overhaul/artifacts/quiet-reader-1.0.0-beta01.apk)**（开发分支，Android 13+，2,728,322 字节 / 2.60 MiB；Release 裁剪构建，测试签名与 0.9.0 一致）。

测试包 SHA-256：`4C44C63D31AF6E05F5FD81B27644BA2F9C0C9C6FAF5534052B5C32FF830D0B0B`。已验证签名与版本元数据；设备视觉、滑动、震动、真实网站和升级迁移仍待验收。

- **统一实色 UI**：RikkaUI 的简洁视觉与 Miuix 控件结合，替换液态玻璃菜单。
- **自定义分组书架**：分组管理、书籍移动、普通/3D 模式共享分组；3D 多书架横向切换与右侧档位滑轨。
- **固定书籍信息区**：左下角展示选中书的书名、作者、累计阅读时长、百分比、章节信息和进度条。
- **自定义书源**：JSON 文件/链接导入、CSS 规则编辑与测试、跨源搜索、目录/正文预览、章节缓存、加入书架、追更和换源。
- **非破坏数据升级**：旧书籍与位置继续保留；新增分组、阅读计时和网络书关联。

以上为开发范围，不代表每项已经验收。正式进展与验证见 [当前进度](docs/当前进度.md) 和 [1.0 开发计划](docs/1.0-开发计划.md)。本轮不包含备份，也不新增笔记、高亮、摘录增强。

体验书架：主页上滑进入书架，点“分组”新建组；选中一本书后，在分组面板点“移到这里”。拖动顶部标题/组名区可横向切组，右侧刻度滑轨也可切组；书本区域的横滑继续用于组内选书。只有一个组时隐藏切组滑轨。

书源使用自定义 CSS 格式，**不支持完整 Legado 规则、JavaScript 执行、登录及多页章节**。不预置第三方书站；格式与示例见 [书源格式](docs/书源格式.md)，网络书交互与限制见 [接入说明](docs/书源界面实现.md)。

## 下载 0.9.0

**[直接下载 0.9.0 APK](https://github.com/lishangyin2008/android-minimal-reader/raw/refs/heads/main/artifacts/quiet-reader-0.9.0-debug.apk)**

- 要求 **Android 13 / API 33 及以上**，`versionCode 14`。
- 调试签名体验包，大小 2,847,819 字节（约 2.72 MiB）。下载后在安卓设备上打开 APK 安装。
- 如果直链无法打开，进入 [APK 文件页](artifacts/quiet-reader-0.9.0-debug.apk)，点击右上角 **Download raw file / 下载原始文件**；私有仓库需要先登录有访问权限的 GitHub 账号。
- SHA-256：`DA7203CCB72DFD7B541F9CB4C46C5366AB99FEA92850341C78B4E979065C8F17`。
- 旧包与版本差异见 [版本归档](docs/版本归档.md)。安装包保存在仓库 `artifacts/`，目前未创建 GitHub Release 页面。

## 0.9.0 已发布功能

- **双模式书架**：立体书架支持惯性滑动、居中吸附与选书反馈；平面书架支持多排封面、上下滚动及模式记忆。
- **本地 TXT 导入**：通过系统文件选择器导入，复制到应用私有目录，以内容哈希去重；每本书独立保存阅读位置。
- **分页阅读**：左右点击或滑动翻页，宽横屏支持双栏；阅读时隐藏系统栏，轻点中央打开阅读菜单。
- **水晶玻璃浮层**：折射外缘、双层边光、触摸高光与不透明乳白内芯；支持浅深材质、入场回弹和页面高度过渡。
- **完整阅读菜单**：目录、书签、排版、主题及跳转进度共用同一浮层，系统返回逐层返回；阅读子页已替换原生弹窗。
- **排版与主题**：字号、行间距、左右留白可调整并预览；主题支持跟随系统、明亮、暗色和暖纸，配置持久保存。
- **书签**：添加当前位置、跳转与删除，每本书最多 200 个。
- 内置原有示例书与 11 本原创短篇/随笔。封面由原生绘制代码生成。

EPUB/PDF、全文搜索、文字选择、高亮与阅读统计仍属后续规划；当前版本尚未完成真机视觉、着色器运行、帧率及生命周期验收。

## 0.9.0 验证情况

0.9.0 Debug / Release 构建成功，Debug APK 签名验证通过；Debug Lint 为 **0 错误、18 警告**。本轮 TXT 解析 78 项、章节索引与样书检查 56 项通过。既有书架和手势检查记录见 [当前进度](docs/当前进度.md)。APK 大小不代表安装占用或实际性能。

## 构建

本开发分支需要 JDK 17、Android SDK Platform 37.0（应用）及 35（既有 BlurView 模块）、Build Tools 36.0.0；Gradle Wrapper 9.3.1、Android Gradle Plugin 9.1.1、Kotlin/Compose 编译插件 2.4.21。最低运行系统为 Android 13。首次构建需要联网下载新增依赖。

Windows 项目内便携工具链：

```powershell
python scripts/setup_tools.py
powershell -ExecutionPolicy Bypass -File scripts/build.ps1 -Release
powershell -ExecutionPolicy Bypass -File scripts/test_gestures.ps1
powershell -ExecutionPolicy Bypass -File scripts/test_txtbook.ps1
powershell -ExecutionPolicy Bypass -File scripts/test_shelf.ps1
powershell -ExecutionPolicy Bypass -File scripts/test_reading_session.ps1
python scripts/setup_source_tests.py
powershell -ExecutionPolicy Bypass -File scripts/test_sources.ps1
powershell -ExecutionPolicy Bypass -File scripts/test_network_text.ps1
```

本地生成优化测试包可在 Release 构建后执行 `scripts/sign_beta.ps1`。它要求已有项目调试密钥，仅用于测试签名，不生成替代密钥，也不是生产发行签名流程。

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
