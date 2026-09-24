# Build APK debug + (tuỳ chọn) cài lên LDPlayer. Dùng: tools\build_android.ps1 [-Install] [-Test]
param([switch]$Install, [switch]$Test)
$ErrorActionPreference = "Continue"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; chcp 65001 | Out-Null
$root = "$env:LOCALAPPDATA\Android"
$env:JAVA_HOME = "$root\jdk17"; $env:ANDROID_HOME = "$root\sdk"
$gradleHome = (Get-ChildItem "$root\gradle" -Directory | Where-Object Name -like "gradle-*" | Select-Object -First 1).FullName
$env:Path = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$gradleHome\bin;$env:Path"
$proj = Join-Path $PSScriptRoot "..\android"
Set-Location $proj
if (-not (Test-Path "$proj\local.properties")) { "sdk.dir=" + $env:ANDROID_HOME.Replace("\", "\\") | Out-File -Encoding ascii "$proj\local.properties" }
if (-not (Test-Path "$proj\gradlew.bat")) { cmd /c "cd /d `"$proj`" && gradle.bat wrapper --gradle-version 8.10.2 2>&1" }

$tasks = @(":core:test")
if (-not $Test) { $tasks += ":app:assembleDebug" }
cmd /c "cd /d `"$proj`" && `"$proj\gradlew.bat`" $($tasks -join ' ') --console=plain 2>&1"
$apk = "$proj\app\build\outputs\apk\debug\app-debug.apk"
if (Test-Path $apk) { Write-Host "APK: $apk ($([math]::Round((Get-Item $apk).Length/1MB,1)) MB)" }

if ($Install -and (Test-Path $apk)) {
    $adb = "D:\LDPlayer\LDPlayer14\adb.exe"
    if (-not (Test-Path $adb)) { $adb = "adb" }
    cmd /c "`"$adb`" connect 127.0.0.1:5555 2>&1"
    cmd /c "`"$adb`" devices 2>&1"
    cmd /c "`"$adb`" install -r `"$apk`" 2>&1"
    cmd /c "`"$adb`" shell monkey -p cotuong.app -c android.intent.category.LAUNCHER 1 2>&1"
}
Write-Host "BUILD DONE"
