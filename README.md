# 静读 · 安卓极简阅读器

Java + Android 原生 View 实现的轻量阅读器。当前为 **0.6.0 验证包：参考项目原版书架 + 真实导入 + 分页阅读**（分支 `dev/archive-shelf`）。

## 体验原型

[下载 0.6.1 清理版 APK](artifacts/quiet-reader-0.6.1-debug.apk)：移除首页残留的固定厚度显示，保留 0.6 书架。版本号 11，书架 296 项测试、Debug/Release 构建及 Lint 通过。

[下载 0.6.0 Debug APK](artifacts/quiet-reader-0.6.0-debug.apk)（Android 6.0 / API 23 及以上，`versionCode 10`）。这是用于体验的调试签名版本，不是正式发行版。文件大小 347,776 字节，SHA-256：`750B9D9FAED5813E666DE2E2A5CA88F8B37A8AEC792647DF474F823A9F23FEBC`。

- 暖白 / 深色首页随系统主题切换，原创山水书封、独立绘制的实体书脊、轻玻璃导航。
- **书架（按参考项目原版移植）**：书脊面 + 封面 + 共用顶点的顶面、静态地面阴影、由远及近的固定遮挡顺序、封面透视、书脊竖排书名与封面板刻线。
- **书脊宽度统一**，不再按正文长度动态变化；0.6.1 同时移除首页遗留的固定 14dp 厚度面与封面右移，书架保持 0.6 的立体结构。
- **书架交互**：横向滑动跟手，松手惯性滑行并吸附到整本；靠近中央的书连续抽出、微微升起，停止后保持悬浮；点击非中央书先居中、再点一次才打开；方向锁定不可反转，横向锁定后不会误触返回首页；**只有明确下滑超过 60dp 才收起书架**；跨书轻微触觉反馈。
- **书架直接开读**：点击书脊，书从书架上抽出上飞、落到画面中间、封面翻开，**直接进入阅读**，不需要再滑一次。
- **真实导入**：右侧胶囊 `+` 调系统文件选择器选 TXT，复制进应用私有目录并入书目库；同一内容按 SHA-256 去重；非文本文件与大文件会被拒绝而不是崩溃。
- **多书**：每本书独立保存阅读位置，首页显示当前书进度，书单按最近阅读排序。首次启动自动登记 5 本原创样书 + 原有示例书。
- **横屏适配**：首页书居左、信息在右；较宽横屏阅读页一屏两页并排（中间一道柔和折痕），一次翻两页，页码显示为「3–4 / 412」。
- **全屏阅读**：进入阅读隐藏状态栏与导航栏，内容铺满屏幕；退出阅读恢复系统栏。
- 系统返回逐层（阅读 → 书架 → 首页 → 退出）；阅读页左右滑动或点击左右区域翻页；页码默认隐藏，轻点中间显示页码与百分比；按字符偏移记住位置。

书架几何、投影、姿态权重与滚动物理**逐公式移植**自开源项目「轻小说文库 · Wenku8 Flutter」的 `ArchiveFileCarousel`（提交 `3e61714`）；未复制其 Dart 源码与资源，来源与 GPL-2.0-or-later 义务见 [NOTICE](NOTICE)，调研见 [纸间文库技术调研](docs/纸间文库技术调研.md)。

内置书籍：原有示例书 `assets/current_book.txt`（493,817 字节，165,449 个非空白字符）与 5 本原创短篇/随笔（`assets/books/`，各约 3,000 汉字）。安装后占用、真机画面、帧率、触摸手感、旋转与生命周期表现均待设备验证。

测试：`scripts/test_txtbook.ps1`（TXT 78 项）、`scripts/test_gestures.ps1`（首页手势 16 项）、`scripts/test_shelf.ps1`（书架模型 82 项 + 滚动物理 194 项 + 方向锁/点击策略 20 项）均为纯 Java 检查。APK 体积上限已放宽到 50MB，当前 Debug 约 0.34MB、Release 约 0.28MB。

## 文档

- [产品需求](docs/产品需求.md)
- [软件架构](docs/软件架构.md)
- [当前进度与验证结果](docs/当前进度.md)
- [完整设计记录](项目设计与进度.md)
- [纸间文库技术调研](docs/纸间文库技术调研.md)

## 构建

需要 JDK 17、Android SDK Platform 35、Build Tools 35.0.0；Gradle Wrapper 为 8.9，Android Gradle Plugin 为 8.7.3。应用无第三方运行时依赖。

已安装 Android Studio 的开发机：配置 JAVA_HOME 和 ANDROID_HOME，执行 `./gradlew :app:assembleDebug :app:lintDebug`（Windows 使用 `gradlew.bat`）。

本项目 Windows 便携环境：

```powershell
python scripts/setup_tools.py
powershell -ExecutionPolicy Bypass -File scripts/build.ps1 -Release
powershell -ExecutionPolicy Bypass -File scripts/test_gestures.ps1
powershell -ExecutionPolicy Bypass -File scripts/test_txtbook.ps1
powershell -ExecutionPolicy Bypass -File scripts/test_shelf.ps1
```

工具下载到被 Git 忽略的 `.tools`，不全局安装。Gradle 首次构建需下载依赖，建议预留至少 3GB 可用空间。中文路径下已设置 Android 路径检查例外；遇到工具路径兼容问题可将项目复制到纯英文路径构建。

Debug 输出：`app/build/outputs/apk/debug/app-debug.apk`（347,776 字节，2026-11-02 00:22 构建）。Release 输出 `app-release-unsigned.apk` 为 285,940 字节（00:24 构建，已启用 R8），尚未配置发行签名，不能直接当成正式安装包分发。工程 `versionName` 为 `0.6.0`（`versionCode 10`）。两个包都远低于 50MB 上限。

## 素材与体积

封面由项目原生绘制代码生成并缓存；未内置字体、照片或第三方 UI 框架。本次尝试 imagegen 两次均失败，因此没有声称使用生成图片。参考图仅用于设计讨论，保存在 `docs/references`，不打包进 APK。

当前 debug 包含 1 本大示例书（493,817 字节）+ 5 本原创样书（合计约 52KB，构建时压缩），比 0.1 的 29,181 字节增大约 297KB。这些体积主要来自内置书籍数据，不代表阅读引擎本身的开销；也不能代表未来加入 EPUB/PDF 后的体积。10MB 安装占用与稳定 60fps 仍是完整产品的待验证目标。
