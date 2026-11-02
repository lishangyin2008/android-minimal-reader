# Pure-Java unit test for TxtBook (encoding fallback, metadata, preface stripping, thickness, line endings, char count).
# Usage (run from anywhere):
#   powershell -ExecutionPolicy Bypass -File scripts\test_txtbook.ps1
# Optional args (useful for read-only validation without writing into the project):
#   -ProjectRoot <project root> -TestFile <TxtBookTest.java> -OutDir <build output dir>
# Env var TXTBOOK_OUT_DIR also overrides the build output dir.
param(
    [string]$ProjectRoot = (Split-Path -Parent $PSScriptRoot),
    [string]$TestFile = '',
    [string]$OutDir = ''
)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$javaRoot = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { Join-Path $ProjectRoot '.tools\jdk' }
if (-not $TestFile) { $TestFile = Join-Path $ProjectRoot 'tests\TxtBookTest.java' }
if (-not $OutDir) {
    $OutDir = if ($env:TXTBOOK_OUT_DIR) { $env:TXTBOOK_OUT_DIR } else { Join-Path $ProjectRoot '.tools\txtbook-tests' }
}
$fixture = Join-Path $ProjectRoot 'app\src\main\assets\current_book.txt'

Push-Location $ProjectRoot
try {
    New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
    & (Join-Path $javaRoot 'bin\javac.exe') -encoding UTF-8 -d $OutDir 'app\src\main\java\com\quietreader\app\TxtBook.java' 'app\src\main\java\com\quietreader\app\ChapterIndex.java' 'tests\ChapterIndexTest.java' $TestFile
    if ($LASTEXITCODE -ne 0) { throw 'TxtBook test compilation failed' }
    & (Join-Path $javaRoot 'bin\java.exe') '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' -cp $OutDir 'com.quietreader.app.TxtBookTest' $fixture
    if ($LASTEXITCODE -ne 0) { throw 'TxtBook tests failed' }
    & (Join-Path $javaRoot 'bin\java.exe') '-Dfile.encoding=UTF-8' -cp $OutDir 'com.quietreader.app.ChapterIndexTest' 'app/src/main/assets/books'
    if ($LASTEXITCODE -ne 0) { throw 'Chapter index tests failed' }
} finally { Pop-Location }
