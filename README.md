# 静读 · 安卓极简阅读器

轻量 Android 阅读器。本分支提供 **1.0.0-beta05 / code 19** 测试版：顶部标签切组、明确的单本/批量分组管理，以及 HTTPS 书源诊断、GBK 配置和站内登录。正式 1.0 尚未发布。

## 1.0 开发中

**[下载 1.0.0-beta05 测试 APK](artifacts/quiet-reader-1.0.0-beta05.apk)** · [GitHub 直接下载](https://github.com/lishangyin2008/android-minimal-reader/raw/refs/heads/feature/1.0-overhaul/artifacts/quiet-reader-1.0.0-beta05.apk)。Android 13+，targetSdk 35，沿用原测试签名。2,789,762 字节（2.66 MiB）。SHA-256：`9645B9C1CCD9E84E2CD6020010785445E9DA6CC63F1570A6165F779C5FC42BB4`。最终验证见 [当前进度](docs/当前进度.md)。私有仓库下载需相应权限。

- **分组切换**：顶部横向标签点击直达，“全部”显示完整分组列表；保留摩天轮过渡、落书后切组和每组选书记忆。组内选书物理参数保持 beta04。
- **书籍分组管理**：“分组 → 选择书籍 / 批量移动”，按书名或作者搜索，逐本勾选、仅选此本、全选筛选结果，再移入已有组或新建组。移动只修改分组归属；删除组不会删除书。
- **书源网络**：每跳 HTTPS 限制、请求与 Location 诊断、显式 GBK 查询编码与响应解码；书源卡片和搜索失败处可打开站内登录，用户自行输入账号，Cookie 与网络客户端共享。
- **Wenku8**：[HTTPS/GBK 配置示例](docs/examples/wenku8-https-gbk.json)；[实际请求与根因记录](docs/书源网络诊断.md)。未登录时站点可能返回 HTTP 登录重定向，App 继续拒绝；先打开 HTTPS 登录页，再重试搜索。也可能遇到 Cloudflare 403。真实登录后的搜索/目录/正文尚未验收。
- **保留**：蓝白双主题、TXT 阅读、Canvas 立体/平面书架、阅读位置、目录、书签、排版、演示数据与网络书缓存/追更/换源。

体验书架：主页上滑进入书架，横滑选书；顶部标签选组，也可在顶部空白区竖拖切组。演示数据仍可在分组管理中添加或清除，用户真实书不会随演示组被删除。

Legado 支持仍是有限 HTML 子集：显式 `@css:`、受限默认 class/id/tag 链、逐父元素非负索引及文本/属性提取。搜索只取第一页；不支持完整 Legado 引擎、JS 规则、XPath、JSONPath、自定义请求头、POST、复杂请求和分页。原生 JSON 网页登录已支持，**Legado 登录脚本与 loginUrl 映射仍不支持**。准确范围与配置见 [书源格式](docs/书源格式.md)。

真机手感、视觉、帧率、横竖屏、大字、覆盖升级、真实 SQLite 批量移动及 Android WebView 登录尚未验收。本轮只构建 APK，没有连接或安装设备。详细交接见 [本轮目标与交接](docs/本轮目标与交接.md)。不包含备份、笔记增强和字体导入。

旧包：[beta04](artifacts/quiet-reader-1.0.0-beta04.apk)、[beta03](artifacts/quiet-reader-1.0.0-beta03.apk)、[beta02](artifacts/quiet-reader-1.0.0-beta02.apk)。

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
