# Cài toolchain Android dạng portable (không cần admin): JDK 17, Android cmdline-tools + SDK, Gradle
$ErrorActionPreference = "Continue"   # lệnh native ghi stderr (java -version) không được làm dừng script
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8; chcp 65001 | Out-Null
$root = "$env:LOCALAPPDATA\Android"
$jdk = "$root\jdk17"; $sdk = "$root\sdk"; $gradleDir = "$root\gradle"
New-Item -ItemType Directory -Force $root | Out-Null
$tmp = "$root\tmp"; New-Item -ItemType Directory -Force $tmp | Out-Null

function Get-Zip($url, $zip, $dest) {
    if (-not (Test-Path $zip) -or (Get-Item $zip).Length -eq 0) { Write-Host ">> tải $url"; curl.exe -L --progress-bar -o $zip $url }
    Write-Host ">> giải nén -> $dest"; Expand-Archive -Path $zip -DestinationPath $dest -Force
}

# 1. JDK 17 (Temurin, zip)
if (-not (Test-Path "$jdk\bin\java.exe")) {
    Get-Zip "https://api.adoptium.net/v3/binary/latest/17/ga/windows/x64/jdk/hotspot/normal/eclipse?project=jdk" "$tmp\jdk17.zip" "$tmp\jdk17"
    $inner = Get-ChildItem "$tmp\jdk17" -Directory | Select-Object -First 1
    Move-Item $inner.FullName $jdk -Force
}
$env:JAVA_HOME = $jdk; $env:Path = "$jdk\bin;$env:Path"
cmd /c "`"$jdk\bin\java.exe`" -version 2>&1"

# 2. Android cmdline-tools + SDK packages
if (-not (Test-Path "$sdk\cmdline-tools\latest\bin\sdkmanager.bat")) {
    Get-Zip "https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip" "$tmp\cmdline-tools.zip" "$tmp\cmdline-tools"
    New-Item -ItemType Directory -Force "$sdk\cmdline-tools" | Out-Null
    Move-Item "$tmp\cmdline-tools\cmdline-tools" "$sdk\cmdline-tools\latest" -Force
}
$env:ANDROID_HOME = $sdk; $env:ANDROID_SDK_ROOT = $sdk
$sdkm = "$sdk\cmdline-tools\latest\bin\sdkmanager.bat"
Write-Host ">> chấp nhận license + cài platform-tools, platforms;android-35, build-tools;35.0.0"
$yes = ("y`n" * 30)
$yes | cmd /c "`"$sdkm`" --sdk_root=`"$sdk`" --licenses 2>&1" | Out-Null
cmd /c "`"$sdkm`" --sdk_root=`"$sdk`" platform-tools platforms;android-35 build-tools;35.0.0 2>&1"

# 3. Gradle
if (-not (Get-ChildItem $gradleDir -Directory -ErrorAction SilentlyContinue | Where-Object Name -like "gradle-*")) {
    Get-Zip "https://services.gradle.org/distributions/gradle-8.10.2-bin.zip" "$tmp\gradle.zip" $gradleDir
}
$gradleHome = (Get-ChildItem $gradleDir -Directory | Where-Object Name -like "gradle-*" | Select-Object -First 1).FullName

# 4. Biến môi trường user
[Environment]::SetEnvironmentVariable("JAVA_HOME", $jdk, "User")
[Environment]::SetEnvironmentVariable("ANDROID_HOME", $sdk, "User")
$userPath = [Environment]::GetEnvironmentVariable("Path", "User")
foreach ($p in @("$jdk\bin", "$sdk\platform-tools", "$gradleHome\bin")) {
    if ($userPath -notlike "*$p*") { $userPath = "$p;$userPath" }
}
[Environment]::SetEnvironmentVariable("Path", $userPath, "User")

Write-Host ""
Write-Host "JAVA_HOME=$jdk"; Write-Host "ANDROID_HOME=$sdk"; Write-Host "GRADLE=$gradleHome"
cmd /c "`"$gradleHome\bin\gradle.bat`" --version 2>&1"
Write-Host "SETUP DONE"
