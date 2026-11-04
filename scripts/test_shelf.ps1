# Shelf tests: physics/geometry (ShelfWaveModel, ShelfWaveScroller), direction lock and tap policy.
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$javaRoot = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { Join-Path $projectRoot '.tools\jdk' }
Push-Location $projectRoot
try {
    $app = 'app\src\main\java\com\quietreader\app'
    $sources = @(
        "$app\ShelfWaveModel.java",
        "$app\ShelfWaveScroller.java",
        "$app\ShelfGesture.java",
        "$app\ShelfTapPolicy.java",
        "$app\ShelfGridModel.java",
        "$app\ShelfOrbit.java",
        'tests\ShelfOrbitTest.java',
        'tests\ShelfGroupTabsTest.java',
        'tests\ShelfGridModelTest.java',
        'tests\ShelfCoreTest.java',
        'tests\ShelfWaveModelTest.java',
        'tests\ShelfWaveScrollerTest.java'
    )
    & (Join-Path $javaRoot 'bin\javac.exe') -encoding UTF-8 -d '.tools\shelf-tests' @sources
    if ($LASTEXITCODE -ne 0) { throw 'Shelf test compilation failed' }
    & (Join-Path $javaRoot 'bin\java.exe') -cp '.tools\shelf-tests' com.quietreader.app.ShelfWaveModelTest
    if ($LASTEXITCODE -ne 0) { throw 'Shelf model tests failed' }
    & (Join-Path $javaRoot 'bin\java.exe') -cp '.tools\shelf-tests' com.quietreader.app.ShelfWaveScrollerTest
    if ($LASTEXITCODE -ne 0) { throw 'Shelf scroller tests failed' }
    & (Join-Path $javaRoot 'bin\java.exe') -cp '.tools\shelf-tests' com.quietreader.app.ShelfCoreTest
    if ($LASTEXITCODE -ne 0) { throw 'Shelf core tests failed' }
    & (Join-Path $javaRoot 'bin\java.exe') -cp '.tools\shelf-tests' com.quietreader.app.ShelfGridModelTest
    if ($LASTEXITCODE -ne 0) { throw 'Shelf grid tests failed' }
    & (Join-Path $javaRoot 'bin\java.exe') -cp '.tools\shelf-tests' ShelfOrbitTest
    if ($LASTEXITCODE -ne 0) { throw 'Shelf orbit tests failed' }
    & (Join-Path $javaRoot 'bin\java.exe') -cp '.tools\shelf-tests' ShelfGroupTabsTest
    if ($LASTEXITCODE -ne 0) { throw 'Shelf group tab tests failed' }
} finally { Pop-Location }
