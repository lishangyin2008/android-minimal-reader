param([ValidateSet('Debug','Release','Lint')][string]$Stage='Debug', [switch]$Clean, [switch]$LowMemory)
$ErrorActionPreference='Stop'
$projectRoot=Split-Path -Parent $PSScriptRoot
Push-Location $projectRoot
try {
    $env:JAVA_HOME=Join-Path $projectRoot '.tools/jdk'
    $env:ANDROID_HOME=Join-Path $projectRoot '.tools/sdk'
    $env:GRADLE_USER_HOME=Join-Path $projectRoot '.tools/gradle-home'
    $env:ANDROID_USER_HOME=Join-Path $projectRoot '.tools/android-user-home'
    # Setting both Android home variables to the same directory is incompatible with AGP.
    Remove-Item Env:ANDROID_PREFS_ROOT -ErrorAction SilentlyContinue
    $task=switch($Stage) {'Debug' {':app:assembleDebug'} 'Release' {':app:assembleRelease'} 'Lint' {':app:lintDebug'}}
    [string[]]$tasks=@($task)
    if($Clean){$tasks=@(':app:clean')+$tasks}
    [string[]]$memoryArgs=@()
    if($LowMemory){
        # Leave native/JIT headroom on the 4 GB build machine; does not change APK runtime settings.
        $memoryArgs=@('-Dorg.gradle.jvmargs=-Xmx1024m -XX:+UseSerialGC -XX:ActiveProcessorCount=2 -XX:ReservedCodeCacheSize=128m -XX:HeapBaseMinAddress=8g -Dfile.encoding=UTF-8')
    }
    & ./gradlew.bat --offline --no-daemon --stacktrace @memoryArgs @tasks
    if($LASTEXITCODE -ne 0){throw "$Stage verification failed: $LASTEXITCODE"}
} finally {Pop-Location}
