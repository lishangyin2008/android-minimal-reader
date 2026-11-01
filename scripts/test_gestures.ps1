$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$javaRoot = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { Join-Path $projectRoot '.tools\jdk' }
Push-Location $projectRoot
try {
    & (Join-Path $javaRoot 'bin\javac.exe') -encoding UTF-8 -d '.tools\gesture-tests' 'app\src\main\java\com\quietreader\app\OpenBookGesture.java' 'tests\OpenBookGestureTest.java'
    if ($LASTEXITCODE -ne 0) { throw 'Gesture test compilation failed' }
    & (Join-Path $javaRoot 'bin\java.exe') -cp '.tools\gesture-tests' OpenBookGestureTest
    if ($LASTEXITCODE -ne 0) { throw 'Gesture tests failed' }
} finally { Pop-Location }
