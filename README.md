# 静读 · 安卓极简阅读器

Java + Android 原生 View 实现的轻量阅读器。当前为 **0.2 原型：含 TXT 分页阅读**。

## 体验原型

[下载 0.3.1 Debug APK](artifacts/quiet-reader-0.3.1-debug.apk)（Android 6.0 / API 23 及以上）。这是用于体验的调试签名版本，不是正式发行版。文件大小 283,763 字节（2026-11-01 16:13 构建），`versionCode 5` / `versionName 0.3.1`。

- 暖白 / 深色首页随系统主题切换，原创山水书封、独立绘制的书脊与纸页、轻玻璃导航。
- 封面左侧是一条融进封面的书脊，**竖排书名**画在书脊上；封面右侧仍保留竖排大标题。
- 首页书名、作者与无障碍文案读取随包 TXT 的解析结果：当前为《不能承受的生命之轻》/ 米兰·昆德拉；下方有一条极简阅读进度。
- **横屏适配**：首页书居左、信息在右；阅读页一屏两页并排（中间一道柔和折痕），一次翻两页，页码显示为「3–4 / 412」。
- 从书封内向左滑动：封面沿书脊翻开，进入分页阅读；短距离松手回弹；系统返回回首页；辅助功能可直接执行“打开书籍”。
- 阅读页逐页显示 TXT 正文：左右滑动或点击屏幕左右区域翻页；页码默认隐藏，轻点屏幕中间显示页码与百分比，再点一次隐藏；按字符偏移记住上次阅读位置。
- 右侧仍只保留“+ / ···”，本次点击仅提示功能后续开放。

本次只内置一本示例 TXT（`app/src/main/assets/current_book.txt`，493,817 字节）。尚未实现书架、导入、目录、选文、排版设置、滚动模式或翻页动画，因此“可以阅读”仅指这一本随包书籍。全书正文 165,449 个非空白字符，书厚按字数估算为 25.4dp，均为源码解析结果；安装后占用、真机画面、帧率、触摸手感、旋转与生命周期表现均待设备验证。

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

Debug 输出：`app/build/outputs/apk/debug/app-debug.apk`（283,763 字节，2026-11-01 16:13 构建）。Release 输出 `app-release-unsigned.apk` 为 240,457 字节（16:14 构建，已启用 R8），尚未配置发行签名，不能直接当成正式安装包分发。工程 `versionName` 为 `0.3.1`（`versionCode 5`）。

## 素材与体积

封面由项目原生绘制代码生成并缓存；未内置字体、照片或第三方 UI 框架。本次尝试 imagegen 两次均失败，因此没有声称使用生成图片。参考图仅用于设计讨论，保存在 `docs/references`，不打包进 APK。

当前 debug 包比 0.1 的 29,181 字节增大约 248KB，主要来自随包的 493,817 字节示例 TXT（构建时压缩），不代表阅读引擎本身的开销；也不能代表未来加入书架、EPUB、PDF 后的体积。10MB 安装占用与稳定 60fps 仍是完整产品的待验证目标。
