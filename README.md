# 静读 · 安卓极简阅读器

Java + Android 原生 View 实现的轻量阅读器。当前为 **0.1 首页交互原型**。

## 体验原型

[下载 Debug APK](artifacts/quiet-reader-0.1.0-debug.apk)（Android 6.0 / API 23 及以上）。这是用于体验的调试签名版本，不是正式发行版。

- 暖白 / 深色首页随系统主题切换，原创山水书封、独立绘制的书脊与纸页、轻玻璃导航。
- 从书封内向左滑动：封面沿书脊翻开，进入《山静日长》原创示例正文。
- 短距离松手回弹；系统返回回首页；辅助功能可直接执行“打开书籍”。
- 右侧仅保留“+ / ···”，本次点击仅提示功能后续开放。

本次尚未实现书籍导入、书架、分页、选文、目录或完整阅读引擎。书厚是示例值；正文可滚动查看。安装后占用、真机画面、帧率均待设备验证。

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
```

工具下载到被 Git 忽略的 `.tools`，不全局安装。Gradle 首次构建需下载依赖，建议预留至少 3GB 可用空间。中文路径下已设置 Android 路径检查例外；遇到工具路径兼容问题可将项目复制到纯英文路径构建。

Debug 输出：`app/build/outputs/apk/debug/app-debug.apk`。Release 输出尚未配置发行签名，不能直接当成正式安装包分发。

## 素材与体积

封面由项目原生绘制代码生成并缓存；未内置字体、照片或第三方 UI 框架。本次尝试 imagegen 两次均失败，因此没有声称使用生成图片。参考图仅用于设计讨论，保存在 `docs/references`，不打包进 APK。

10MB 安装占用与稳定 60fps 是完整产品的待验证目标。当前原型体积不能代表未来加入 TXT、EPUB、PDF 后的体积。


