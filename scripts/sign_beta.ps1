param([ValidatePattern('^\d+\.\d+\.\d+(-[A-Za-z0-9.]+)?$')][string]$Version='1.0.0-beta01')
$ErrorActionPreference='Stop'
$projectRoot=Split-Path -Parent $PSScriptRoot
$sdkRoot=if($env:ANDROID_HOME){$env:ANDROID_HOME}else{Join-Path $projectRoot '.tools\sdk'}
if(-not $env:JAVA_HOME){$env:JAVA_HOME=Join-Path $projectRoot '.tools\jdk'}
$keyHome=if($env:ANDROID_USER_HOME){$env:ANDROID_USER_HOME}else{Join-Path $projectRoot '.tools\android-user-home'}
$key=Join-Path $keyHome 'debug.keystore'
$unsigned=Join-Path $projectRoot 'app\build\outputs\apk\release\app-release-unsigned.apk'
if(-not (Test-Path -LiteralPath $unsigned)){throw 'Build assembleRelease before signing.'}
if(-not (Test-Path -LiteralPath $key)){throw 'The existing project debug signing key is required; no replacement key is generated.'}
$tools=Join-Path $sdkRoot 'build-tools\36.0.0'
$work=Join-Path $projectRoot '.tools\beta-signing'
New-Item -ItemType Directory -Force -Path $work | Out-Null
$aligned=Join-Path $work "quiet-reader-$Version-aligned.apk"
$output=Join-Path $projectRoot "artifacts\quiet-reader-$Version.apk"
& (Join-Path $tools 'zipalign.exe') -f -P 16 4 $unsigned $aligned
if($LASTEXITCODE -ne 0){throw 'APK alignment failed'}
# Standard Android debug credentials: this is a test distribution, not a production signing flow.
& (Join-Path $tools 'apksigner.bat') sign --v4-signing-enabled false --ks $key --ks-key-alias androiddebugkey `
    --ks-pass pass:android --key-pass pass:android --out $output $aligned
if($LASTEXITCODE -ne 0){throw 'Beta signing failed'}
& (Join-Path $tools 'apksigner.bat') verify --print-certs $output
if($LASTEXITCODE -ne 0){throw 'Signed beta verification failed'}
Get-Item -LiteralPath $output | Select-Object FullName,Length
Get-FileHash -LiteralPath $output -Algorithm SHA256 | Select-Object Hash
