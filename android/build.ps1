# 构建 DS4 → iPad 安卓 App（无需 Android Studio / Gradle）
# 依赖：JDK 8、Android SDK build-tools、platforms\android-29
# 用法：powershell -ExecutionPolicy Bypass -File build.ps1

$ErrorActionPreference = "Stop"

$Sdk   = "$env:LOCALAPPDATA\Android\Sdk"
$Bt    = Join-Path $Sdk "build-tools\30.0.3"
$Java  = "D:\install_dev\java1.8\bin"
$Jar   = Join-Path $Sdk "platforms\android-32\android.jar"
$Root  = Split-Path -Parent $MyInvocation.MyCommand.Path
$App   = Join-Path $Root "app"
$Out   = Join-Path $Root "out"
$Pkg   = "com.jamlee.ds4ipad"

if (-not (Test-Path $Jar)) {
    $alt = Get-ChildItem (Join-Path $Sdk "platforms") -Directory |
           Where-Object { $_.Name -like "android-*" } |
           Sort-Object { [int]($_.Name -replace "android-","") } -Descending |
           Select-Object -First 1
    $Jar = Join-Path $alt.FullName "android.jar"
}
if (-not (Test-Path $Jar)) { throw "找不到 android.jar" }

# 只清构建中间件，保留手工放进去的 ds4net 等产物
Remove-Item -Recurse -Force "$Out\gen", "$Out\classes", "$Out\dex" -ErrorAction SilentlyContinue
Remove-Item -Force "$Out\app.apk", "$Out\app-aligned.apk" -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path "$Out\gen", "$Out\classes", "$Out\dex" | Out-Null

# 1) 生成 R.java
& "$Bt\aapt.exe" package -f -m -J "$Out\gen" -M "$App\AndroidManifest.xml" -S "$App\res" -I $Jar

# 2) 编译 Java
$src = Get-ChildItem "$App\src" -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$gen = Get-ChildItem "$Out\gen" -Recurse -Filter *.java -ErrorAction SilentlyContinue | ForEach-Object { $_.FullName }
& "$Java\javac.exe" -encoding UTF-8 -source 1.8 -target 1.8 -bootclasspath $Jar `
    -d "$Out\classes" ($src + $gen)
if ($LASTEXITCODE -ne 0) { throw "javac 失败，见上面的报错" }

# 3) dex（d8.bat 静默失效，直接调 jar；打包成 jar 再喂给 d8 更稳）
& "$Java\jar.exe" cf "$Out\classes.jar" -C "$Out\classes" .
& "$Java\java.exe" -cp "$Bt\lib\d8.jar" com.android.tools.r8.D8 --release `
    --lib $Jar --min-api 26 --output "$Out\dex" "$Out\classes.jar"
if (-not (Test-Path "$Out\dex\classes.dex")) { throw "d8 未产出 classes.dex" }

# 4) 打包（ds4net 一起塞进 assets，App 自己解出来跑，不再需要 adb push）
Copy-Item "$Out\dex\classes.dex" "$Out\classes.dex" -Force
$Relay = "$Out\ds4net"
if (-not (Test-Path $Relay)) { $Relay = "$Root\native\out\ds4net" }
New-Item -ItemType Directory -Force -Path "$Out\assets" | Out-Null
if (Test-Path $Relay) { Copy-Item $Relay "$Out\assets\ds4net" -Force }
else { throw "找不到 ds4net：先编译 native，或把现成二进制放到 $Out\ds4net" }

& "$Bt\aapt.exe" package -f -M "$App\AndroidManifest.xml" -S "$App\res" -I $Jar -F "$Out\app.apk"
Push-Location $Out
& "$Bt\aapt.exe" add app.apk classes.dex assets/ds4net
if ($LASTEXITCODE -ne 0) { Pop-Location; throw "aapt add 失败" }
Pop-Location

# 5) 对齐 + 签名
& "$Bt\zipalign.exe" -f 4 "$Out\app.apk" "$Out\app-aligned.apk"
$Ks = Join-Path $Root "ds4ipad.jks"
if (-not (Test-Path $Ks)) {
    & "$Java\keytool.exe" -genkeypair -keystore $Ks -alias ds4ipad -storetype JKS `
        -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 `
        -dname "CN=ds4ipad, OU=jamlee, O=jamlee, L=Wuhan, S=Hubei, C=CN" | Out-Null
}
& "$Bt\apksigner.bat" sign --ks $Ks --ks-pass pass:android --key-pass pass:android `
    --out "$Out\DSiPad.apk" "$Out\app-aligned.apk"

if (Test-Path "$Out\DSiPad.apk") {
    "OK -> $Out\DSiPad.apk  (" + [math]::Round((Get-Item "$Out\DSiPad.apk").Length / 1KB, 1) + " KB)"
} else {
    throw "构建失败"
}
