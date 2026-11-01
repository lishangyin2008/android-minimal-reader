# 静读 · 安卓极简阅读器

Java + Android 原生 View 实现的轻量阅读器。当前为 **0.4 原型：书架 + 真实导入 + 分页阅读**。

## 体验原型

[下载 0.4.0 Debug APK](artifacts/quiet-reader-0.4.0-debug.apk)（Android 6.0 / API 23 及以上）。这是用于体验的调试签名版本，不是正式发行版。文件大小 327,573 字节（2026-11-01 16:44 构建），`versionCode 6` / `versionName 0.4.0`。

- 暖白 / 深色首页随系统主题切换，原创山水书封、独立绘制的书脊、轻玻璃导航。
- 封面左侧是一条融进封面的书脊，**竖排书名**画在书脊上；封面右侧保留竖排大标题；首页不再展示书页厚度。
- **书架**：首页上滑展开一排竖直书脊，书名竖排、当前书居中；左右拖动吸附、点击书脊打开该书；下滑或返回收起。
- **真实导入**：右侧胶囊 `+` 调系统文件选择器选 TXT，复制进应用私有目录并入书目库；同一内容按 SHA-256 去重。
- **多书**：每本书独立保存阅读位置，首页显示当前书进度，书单按最近阅读排序。首次启动自动登记 5 本原创样书 + 原有示例书。
- **横屏适配**：首页书居左、信息在右；阅读页一屏两页并排（中间一道柔和折痕），一次翻两页，页码显示为「3–4 / 412」。
- **全屏阅读**：进入阅读隐藏状态栏与导航栏，内容铺满屏幕；横屏不再有上下空带；退出阅读恢复系统栏。
- 从书封内向左滑动进入分页阅读；短距离松手回弹；系统返回逐层（阅读 → 书架 → 首页 → 退出）。
- 阅读页左右滑动或点击左右区域翻页；页码默认隐藏，轻点中间显示页码与百分比；按字符偏移记住位置。

内置书籍：原有示例书 `assets/current_book.txt`（493,817 字节，165,449 个非空白字符）与 5 本原创短篇/随笔（`assets/books/`，各约 3,000 汉字）。安装后占用、真机画面、帧率、触摸手感、旋转与生命周期表现均待设备验证。

测试：`scripts/test_txtbook.ps1`（TxtBook 纯 Java，88 项断言 0 失败）与 `scripts/test_gestures.ps1`（16 项手势检查）在本机构建前均通过。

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
```

工具下载到被 Git 忽略的 `.tools`，不全局安装。Gradle 首次构建需下载依赖，建议预留至少 3GB 可用空间。中文路径下已设置 Android 路径检查例外；遇到工具路径兼容问题可将项目复制到纯英文路径构建。

Debug 输出：`app/build/outputs/apk/debug/app-debug.apk`（327,573 字节，2026-11-01 16:44 构建）。Release 输出 `app-release-unsigned.apk` 为 275,764 字节（16:45 构建，已启用 R8），尚未配置发行签名，不能直接当成正式安装包分发。工程 `versionName` 为 `0.4.0`（`versionCode 6`）。

## 素材与体积

封面由项目原生绘制代码生成并缓存；未内置字体、照片或第三方 UI 框架。本次尝试 imagegen 两次均失败，因此没有声称使用生成图片。参考图仅用于设计讨论，保存在 `docs/references`，不打包进 APK。

当前 debug 包含 1 本大示例书（493,817 字节）+ 5 本原创样书（合计约 52KB，构建时压缩），比 0.1 的 29,181 字节增大约 291KB。这些体积主要来自内置书籍数据，不代表阅读引擎本身的开销；也不能代表未来加入 EPUB/PDF 后的体积。10MB 安装占用与稳定 60fps 仍是完整产品的待验证目标。
