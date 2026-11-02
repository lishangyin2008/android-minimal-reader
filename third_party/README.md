# Third-party components

## 1.0 Compose and source dependencies

These are Maven dependencies, not copied implementations:

- RikkaUI foundation/components `0.3.0`, Apache-2.0: https://github.com/rainxchzed/RikkaUi
- Miuix UI `0.9.4` (and its transitive modules), Apache-2.0: https://github.com/compose-miuix-ui/miuix
- jsoup `1.21.2`, MIT: https://jsoup.org/ . Used for CSS rules and HTML extraction, not script execution.
- AndroidX Activity, Lifecycle, SavedState and Compose; Kotlin and kotlinx.coroutines are resolved through the build. Their upstream metadata and notices remain authoritative.

The JVM source-rule tests additionally use `org.json:json:20250517`; that jar is downloaded into ignored research storage by `scripts/setup_source_tests.py` and is not bundled into the application (Android supplies `org.json`).

## Historical reader glass implementation

- `blurview/src`: Dimezis/BlurView `version-3.2.0`, Apache-2.0, https://github.com/Dimezis/BlurView/tree/version-3.2.0 . Sources retained; local build uses compileSdk 35 / minSdk 23 and omits upstream publishing/test plugins.
- `GlassMaterials.LensView`: reduced Java/AGSL adaptation of QWEA0/Liquid-Glass-Android `GlassLensRenderer.kt` fetched 2026-11-02, MIT, https://github.com/QWEA0/Liquid-Glass-Android . Retains rounded-box distance, normal and inverse-power bevel approach; removes dispersion, merging, native code and sensors. API 33+ only; API 23–32 uses gradient/rim material.
- License texts are in `licenses/`. No claim is made that the complete QWEA0 library is integrated.

The BlurTarget contains only the reader. Menu overlays must be siblings of that target to avoid sampling themselves.

Local source change: `BlurView.destroy()` releases the controller for one-shot menus (called on detach), preventing RenderScript contexts accumulating on API 23–30. License texts also ship in the APK assets.
