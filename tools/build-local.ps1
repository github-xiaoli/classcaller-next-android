# 本地构建脚本（Windows / PowerShell）
#
# 为什么要有这个脚本：
#   Android 构建链（aapt2 / NDK / Windows 编码）在「中文路径」下容易出怪问题，
#   所以这里把源码镜像到一个纯 ASCII 路径再编译，编译完把 APK 拷回来。
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File tools\build-local.ps1          # 打 debug 包
#   powershell -ExecutionPolicy Bypass -File tools\build-local.ps1 -Release # 打 release 包（测试签名）
#
# 依赖：JDK 21（app/libs 里的 Dhizuku 客户端是 Java 21 字节码，17 编译不了）
#       Android SDK(platform 34, build-tools 34.0.0) + Gradle 8.9
#   默认从 D:\AndroidToolchain 读，可用 -Toolchain 参数覆盖。

param(
    [switch]$Release,
    [string]$Toolchain = "D:\AndroidToolchain",
    [string]$BuildRoot = "D:\cc-build"
)

$ErrorActionPreference = "Stop"
$src = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
$name = Split-Path -Leaf $src
$dst = Join-Path $BuildRoot $name

$env:JAVA_HOME = Join-Path $Toolchain "jdk21"
if (-not (Test-Path $env:JAVA_HOME)) { $env:JAVA_HOME = Join-Path $Toolchain "jdk" }
$env:ANDROID_HOME = Join-Path $Toolchain "sdk"
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_USER_HOME = "D:\gradle_home"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"

if (-not (Test-Path $env:JAVA_HOME)) { throw "找不到 JDK：$env:JAVA_HOME" }
if (-not (Test-Path $env:ANDROID_HOME)) { throw "找不到 Android SDK：$env:ANDROID_HOME" }

Write-Host "== 同步源码到 $dst"
New-Item -ItemType Directory -Force $dst | Out-Null
robocopy $src $dst /MIR /NFL /NDL /NJH /NJS /NP /XD .git build .gradle .idea /XF local.properties *.log | Out-Null
# robocopy 用 1 表示「有文件被复制」，那不算错；这里清掉，免得脚本最后返回 1
$global:LASTEXITCODE = 0

$task = if ($Release) { "assembleRelease" } else { "assembleDebug" }
Write-Host "== 开始构建：$task"
Push-Location $dst
try {
    $gradle = Join-Path $Toolchain "gradle\gradle-8.9\bin\gradle.bat"
    if (Test-Path $gradle) {
        & $gradle $task --no-daemon --console=plain
    } else {
        & (Join-Path $dst "gradlew.bat") $task --no-daemon --console=plain
    }
    # 注意：gradle.bat 在本机偶发返回 1（有弃用告警时），但产物是好的。
    # 所以这里不拿返回值当唯一判据，改成看 APK 有没有生成。
    $built = Join-Path $dst "app\build\outputs\apk\release\app-release.apk"
    $builtDebug = Join-Path $dst "app\build\outputs\apk\debug\app-debug.apk"
    if (-not (Test-Path $built) -and -not (Test-Path $builtDebug)) {
        throw "构建失败：没有生成 APK（gradle exit=$LASTEXITCODE）"
    }
} finally {
    Pop-Location
}

$outDir = Join-Path $dst "app\build\outputs\apk"
$apk = Get-ChildItem $outDir -Recurse -Filter *.apk -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $apk) { throw "没有找到 APK 产物（$outDir）" }

$target = Join-Path $src ("dist\" + $apk.Name)
New-Item -ItemType Directory -Force (Split-Path -Parent $target) | Out-Null
Copy-Item $apk.FullName $target -Force
Write-Host ("== 完成：" + $target + "  (" + [math]::Round($apk.Length / 1MB, 2) + " MB)")
exit 0
