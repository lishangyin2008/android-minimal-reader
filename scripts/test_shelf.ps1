$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$javaRoot = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { Join-Path $projectRoot '.tools\jdk' }
Push-Location $projectRoot
try {
    $sources = @(
        'app\src\main\java\com\quietreader\app\SpineMetrics.java',
        'app\src\main\java\com\quietreader\app\ShelfGeometry.java',
        'app\src\main\java\com\quietreader\app\ShelfGesture.java',
        'app\src\main\java\com\quietreader\app\ShelfTapPolicy.java',
        'tests\ShelfCoreTest.java'
    )
    & (Join-Path $javaRoot 'bin\javac.exe') -encoding UTF-8 -d '.tools\shelf-tests' @sources
    if ($LASTEXITCODE -ne 0) { throw 'Shelf core test compilation failed' }
    & (Join-Path $javaRoot 'bin\java.exe') -cp '.tools\shelf-tests' com.quietreader.app.ShelfCoreTest
    if ($LASTEXITCODE -ne 0) { throw 'Shelf core tests failed' }
} finally { Pop-Location }
