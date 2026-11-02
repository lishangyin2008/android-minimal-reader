param([switch]$Release)
$ErrorActionPreference='Stop'
$projectRoot=Split-Path -Parent $PSScriptRoot
if(-not $env:JAVA_HOME){
    $portableJdk=Join-Path $projectRoot '.tools\jdk'
    if(-not (Test-Path (Join-Path $portableJdk 'bin\java.exe'))){throw 'Set JAVA_HOME to JDK 17, or run scripts/setup_tools.py first.'}
    $env:JAVA_HOME=$portableJdk
}
$env:ANDROID_HOME=Join-Path $projectRoot '.tools\sdk'
$env:GRADLE_USER_HOME=Join-Path $projectRoot '.tools\gradle-home'
$env:ANDROID_USER_HOME=Join-Path $projectRoot '.tools\android-user-home'
& (Join-Path $PSScriptRoot 'build.ps1') -Release:$Release
if($LASTEXITCODE -ne 0){exit $LASTEXITCODE}
