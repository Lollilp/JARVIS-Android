[CmdletBinding()]
param(
    [string] $AndroidSdk = $env:ANDROID_HOME,
    [string] $Python = "python",
    [string] $CacheDirectory = (Join-Path $env:LOCALAPPDATA "JARVIS-Cloud-Core-Lab")
)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

function Invoke-Checked {
    param([string] $Executable, [string[]] $Arguments)
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$Executable failed with exit code $LASTEXITCODE"
    }
}

if (-not $AndroidSdk) { $AndroidSdk = $env:ANDROID_SDK_ROOT }
if (-not $AndroidSdk) { throw "Set ANDROID_HOME or pass -AndroidSdk." }
$AndroidSdk = (Resolve-Path -LiteralPath $AndroidSdk).Path
if (-not (Test-Path (Join-Path $AndroidSdk "platforms\android-37.0\android.jar")) -or
        -not (Test-Path (Join-Path $AndroidSdk "build-tools\37.0.0\aapt2.exe"))) {
    throw "Install platforms;android-37.0 and build-tools;37.0.0 via sdkmanager.bat."
}
if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME "bin\java.exe"))) {
    throw "Point JAVA_HOME at an installed JDK 21."
}

$pythonExe = (Get-Command $Python -CommandType Application | Select-Object -First 1).Source
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot "..\..")).Path
$cache = (New-Item -ItemType Directory -Force -Path $CacheDirectory).FullName
$modelArchive = Join-Path $cache "vosk-model-small-ru-0.22.zip"
$modelSha = "961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4"
if (-not (Test-Path -LiteralPath $modelArchive)) {
    $download = Join-Path $cache ([guid]::NewGuid().ToString() + ".zip")
    try {
        $modelUrl = "https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip"
        Invoke-WebRequest -UseBasicParsing -Uri $modelUrl -OutFile $download
        if ((Get-FileHash -LiteralPath $download -Algorithm SHA256).Hash -ne $modelSha) {
            throw "Vosk archive SHA-256 mismatch."
        }
        Move-Item -LiteralPath $download -Destination $modelArchive
    } finally {
        if (Test-Path -LiteralPath $download) { Remove-Item -LiteralPath $download }
    }
}
if ((Get-FileHash -LiteralPath $modelArchive -Algorithm SHA256).Hash -ne $modelSha) {
    throw "The cached Vosk archive failed SHA-256 verification."
}

$workspace = Join-Path $env:TEMP ("jarvis-cloud-lab-" + [guid]::NewGuid().ToString())
New-Item -ItemType Directory -Path $workspace | Out-Null
$oldAndroidHome = $env:ANDROID_HOME
$oldAndroidSdk = $env:ANDROID_SDK_ROOT
$oldPyBytecode = $env:PYTHONDONTWRITEBYTECODE
Push-Location $repo
try {
    Expand-Archive -LiteralPath $modelArchive -DestinationPath $workspace
    Rename-Item -LiteralPath (Join-Path $workspace "vosk-model-small-ru-0.22") -NewName "ru-vosk"
    $env:ANDROID_HOME = $AndroidSdk
    $env:ANDROID_SDK_ROOT = $AndroidSdk
    $env:PYTHONDONTWRITEBYTECODE = "1"
    Invoke-Checked -Executable $pythonExe -Arguments @(
        "-c", "import sys; sys.exit(sys.version_info < (3, 10))"
    )
    Invoke-Checked -Executable $pythonExe -Arguments @(
        "-m", "unittest", "discover", "-s", "cloud-core-lab/commands", "-v"
    )
    Invoke-Checked -Executable (Join-Path $repo "gradlew.bat") -Arguments @(
        "--no-daemon", "-PcloudCoreLab=true", "-PcloudCoreAssets=$workspace", "-PcloudCorePython=$pythonExe",
        ":cloud-core-lab:testDebugUnitTest", ":cloud-core-lab:lintRelease", ":cloud-core-lab:assembleRelease"
    )
    Write-Output (Join-Path $repo "cloud-core-lab\build\outputs\apk\release\cloud-core-lab-release-unsigned.apk")
} finally {
    Pop-Location
    $env:ANDROID_HOME = $oldAndroidHome
    $env:ANDROID_SDK_ROOT = $oldAndroidSdk
    $env:PYTHONDONTWRITEBYTECODE = $oldPyBytecode
    Remove-Item -LiteralPath $workspace -Recurse -Force
}
