# 静读 · 安卓极简阅读器

轻量 Android 阅读器。本分支提供 **1.0.0-beta02 / code 16** 测试版：循环摩天轮分组书架、蓝白双主题，以及 Legado JSON 的简单 CSS 规则子集。实际接入 RikkaUI 与 Miuix，保留 TXT 阅读和 Canvas 立体书架引擎。正式 1.0 尚未发布。

## 1.0 开发中

本分支包含尚未完成真机验收的更新，下面的 0.9.0 下载仍是旧版。**[下载 1.0.0-beta02 测试 APK](https://github.com/lishangyin2008/android-minimal-reader/raw/refs/heads/feature/1.0-overhaul/artifacts/quiet-reader-1.0.0-beta02.apk)**（开发分支，Android 13+，2,695,554 字节 / 2.57 MiB；Release 裁剪构建，与 beta01 / 0.9 同测试签名）。

SHA-256：`AFF18F928C2034DA75E7BF7F9C5A8AC89175BF5BFAC4D778173A7D7B0B3DFE31`。Debug / Release 构建通过，Lint 0 错误、21 警告；详见 [版本归档](docs/版本归档.md)。

设备视觉、滑动、震动、真实网站和升级迁移仍待验收；本地构建与回归结果见 [当前进度](docs/当前进度.md)。beta01 和 0.9 的包继续保留。

- **蓝白双主题**：浅色冷白与蓝色强调、深色蓝灰对应配色；正文纸张主题独立保留。
- **摩天轮分组书架**：右下圆心的循环圆弧，分组座舱保持直立；拖动时邻组聚拢，松手吸附后沿原弧散开。分组管理、书籍移动与两种展示模式保留。
- **半圆刻度转盘**：贴右边拨动、按住略微放大、逐档轻触觉。转动期间左上显示候选组名，隐藏左下书籍信息，稳定后恢复。
- **自定义书源**：原生 JSON 与 Legado 显式 `@css:` 简单规则子集导入、跨源搜索、目录/正文预览、缓存、加入书架、追更和换源。
- **非破坏数据升级**：旧书籍与位置继续保留；新增分组、阅读计时和网络书关联。

以上为开发范围，不代表每项已经验收。正式进展与验证见 [当前进度](docs/当前进度.md) 和 [1.0 开发计划](docs/1.0-开发计划.md)。本轮不包含备份，也不新增笔记、高亮、摘录增强。

体验书架：主页上滑进入书架，点“分组”新建组；选中一本书后，在分组面板点“移到这里”。沿右侧半圆刻度拨动，或拖动顶部标题/组名空白区切组；书本区域的横滑继续用于组内选书。只有一个组时隐藏转盘。转盘支持无障碍上一组/下一组操作。

Legado 支持仅限显式 `@css:` 的简单 HTML 书源，搜索只取第一页；**不支持默认链式规则、完整 Legado 引擎、JavaScript、XPath、JSONPath、自定义请求头、POST、登录及多页章节**。不支持的字段会在导入时指出原因，批量导入失败不改动已有书源。不预置第三方书站；格式与示例见 [书源格式](docs/书源格式.md)，本轮设计与交接见 [目标方案](docs/本轮目标与交接.md)。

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
