# Run from PowerShell with JDK 17, Gradle 8.9, SDK 35, NDK 27.x and Rust installed.
# This builds and verifies a debug-signed APK; it does not publish anything.
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
function Run-Checked([string]$Command, [string[]]$Arguments) {
    & $Command @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Command failed with exit code $LASTEXITCODE" }
}
Push-Location (Join-Path $PSScriptRoot '..')
try {
    if (!(Get-Command gradle -ErrorAction SilentlyContinue)) { throw 'Gradle 8.9 required' }
    if (!(Get-Command cargo -ErrorAction SilentlyContinue)) { throw 'Rust and cargo required' }
    if (!$env:ANDROID_HOME -or !(Test-Path $env:ANDROID_HOME)) { throw 'Set ANDROID_HOME to Android SDK' }
    if (!$env:ANDROID_NDK_HOME -or !(Test-Path $env:ANDROID_NDK_HOME)) { throw 'Set ANDROID_NDK_HOME to Android NDK' }
    $signer = Get-ChildItem (Join-Path $env:ANDROID_HOME 'build-tools') -Directory | Sort-Object Name -Descending | ForEach-Object { Join-Path $_.FullName 'apksigner.bat' } | Where-Object { Test-Path $_ } | Select-Object -First 1
    if (!$signer) { throw 'Android SDK build-tools/apksigner.bat required' }
    Run-Checked cargo @('ndk','--version')
    Push-Location core
    try {
        Run-Checked cargo @('test')
        Run-Checked cargo @('ndk','-t','arm64-v8a','-t','armeabi-v7a','-t','x86_64','-o','../app/src/main/jniLibs','build','--release')
    } finally { Pop-Location }
    Run-Checked gradle @('--no-daemon',':app:assembleDebug')
    $apk = 'app/build/outputs/apk/debug/app-debug.apk'
    Run-Checked $signer @('verify','--verbose','--print-certs',$apk)
    Copy-Item $apk 'MusicKioku.apk' -Force
    Get-FileHash 'MusicKioku.apk' -Algorithm SHA256
} finally { Pop-Location }
