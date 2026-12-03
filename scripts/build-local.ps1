param(
    [string]$ToolchainDir = $(if ($env:XIAOAIWAKE_TOOLCHAIN) { $env:XIAOAIWAKE_TOOLCHAIN } else { Join-Path (Split-Path -Parent $PSScriptRoot) "..\.toolchain" })
)

$ErrorActionPreference = 'Stop'

$repo = Split-Path -Parent $PSScriptRoot
$tc = (Resolve-Path $ToolchainDir).Path
$jdk = Join-Path $tc 'jdk17\jdk-17.0.21.1+2'
if (-not (Test-Path $jdk)) {
    $jdkCandidate = Get-ChildItem (Join-Path $tc 'jdk17') -Directory -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($jdkCandidate) { $jdk = $jdkCandidate.FullName }
}
$sdk = Join-Path $tc 'android-sdk'
$buildTools = Join-Path $sdk 'build-tools\34.0.0'
$androidJar = Join-Path $sdk 'platforms\android-34\android.jar'
$aarFile = Join-Path $repo 'app\libs\sherpa-onnx-2.0.3.aar'
$aarExtracted = Join-Path $repo 'build\aar_extracted'
$kotlinJar = Join-Path $tc 'libs\kotlin-stdlib-2.0.21.jar'

if (-not (Test-Path $aarFile)) {
    $fallbackAar = Join-Path $tc 'libs\sherpa-onnx-2.0.3.aar'
    if (Test-Path $fallbackAar) {
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $aarFile) | Out-Null
        Copy-Item $fallbackAar $aarFile -Force
    } else {
        throw "Missing sherpa-onnx-2.0.3.aar in app/libs/ or toolchain libs/"
    }
}

$env:JAVA_HOME = $jdk
$env:Path = "$jdk\bin;$buildTools;$env:Path"

$build = Join-Path $repo 'build'
if (Test-Path $build) { Remove-Item -Recurse -Force $build }
New-Item -ItemType Directory -Force -Path `
    "$build\res_compiled", `
    "$build\gen", `
    "$build\obj", `
    "$build\dex", `
    $aarExtracted | Out-Null

Write-Host "0. Extracting sherpa-onnx-2.0.3.aar..."
python -c @"
import zipfile
with zipfile.ZipFile(r'$aarFile', 'r') as zf:
    zf.extractall(r'$aarExtracted')
"@
if ($LASTEXITCODE -ne 0) { throw "Failed to extract AAR" }

$aarClasses = Join-Path $aarExtracted 'classes.jar'
$jniDir = Join-Path $aarExtracted 'jni\arm64-v8a'

$manifestSrc = Join-Path $repo 'app\src\main\AndroidManifest.xml'
$manifestTmp = Join-Path $build 'AndroidManifest.xml'
$manifestXml = Get-Content $manifestSrc -Raw -Encoding UTF8
$manifestXml = $manifestXml -replace '<manifest xmlns:android="http://schemas.android.com/apk/res/android">', "<manifest xmlns:android=`"http://schemas.android.com/apk/res/android`" package=`"io.github.ryosxu.xiaoaiwake`" android:versionCode=`"1`" android:versionName=`"1.0.0`">`r`n    <uses-sdk android:minSdkVersion=`"26`" android:targetSdkVersion=`"34`" />"
[System.IO.File]::WriteAllText($manifestTmp, $manifestXml, [System.Text.UTF8Encoding]::new($false))

Write-Host "1. Compiling resources with aapt2..."
$resDir = Join-Path $repo 'app\src\main\res'
$resFiles = Get-ChildItem -Path $resDir -Recurse -File
foreach ($f in $resFiles) {
    & "$buildTools\aapt2.exe" compile $f.FullName -o "$build\res_compiled"
    if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed on $($f.FullName)" }
}

$compiledFlat = Get-ChildItem "$build\res_compiled\*.flat" | ForEach-Object { $_.FullName }
& "$buildTools\aapt2.exe" link `
    -I $androidJar `
    --manifest $manifestTmp `
    -A (Join-Path $repo 'app\src\main\assets') `
    --java "$build\gen" `
    -o "$build\unsigned.apk" `
    --auto-add-overlay `
    @compiledFlat
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "2. Compiling Java sources with javac..."
$srcDir = Join-Path $repo 'app\src\main\java'
$javaFiles = @(Get-ChildItem -Path $srcDir,"$build\gen" -Recurse -Filter *.java | ForEach-Object { $_.FullName })
& "$jdk\bin\javac.exe" `
    -encoding UTF-8 `
    -source 11 -target 11 `
    -cp "$androidJar;$aarClasses;$kotlinJar" `
    -d "$build\obj" `
    @javaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "3. Dexing with d8..."
$classFiles = @(Get-ChildItem -Path "$build\obj" -Recurse -Filter *.class | ForEach-Object { $_.FullName })
& "$buildTools\d8.bat" `
    --min-api 26 `
    --lib $androidJar `
    --output "$build\dex" `
    @classFiles $aarClasses $kotlinJar
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "4. Packaging dex and arm64-v8a native libraries into APK..."
python -c @"
import os, zipfile, shutil

apk_in = r'$build\unsigned.apk'
apk_pkg = r'$build\packaged.apk'
shutil.copy2(apk_in, apk_pkg)

with zipfile.ZipFile(apk_pkg, 'a') as zf:
    for fn in sorted(os.listdir(r'$build\dex')):
        if fn.endswith('.dex'):
            zf.write(os.path.join(r'$build\dex', fn), fn, compress_type=zipfile.ZIP_DEFLATED)
    for fn in sorted(os.listdir(r'$jniDir')):
        if fn.endswith('.so'):
            zf.write(os.path.join(r'$jniDir', fn), 'lib/arm64-v8a/' + fn, compress_type=zipfile.ZIP_STORED)
"@
if ($LASTEXITCODE -ne 0) { throw "python packaging failed" }

Write-Host "5. Running zipalign..."
& "$buildTools\zipalign.exe" -p -f 4 "$build\packaged.apk" "$build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "6. Signing APK with apksigner..."
$ks = Join-Path $repo 'debug.keystore'
if (-not (Test-Path $ks)) {
    & "$jdk\bin\keytool.exe" -genkeypair -v -keystore $ks -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=xiaoaiwake,O=ryosxu,C=CN"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

$outApk = Join-Path $build 'xiaoaiwake-v1.0.0.apk'
& "$buildTools\apksigner.bat" sign --ks $ks --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android --out $outApk "$build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

Write-Host "7. Verifying APK signature..."
& "$buildTools\apksigner.bat" verify --verbose $outApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

Get-Item $outApk | Select-Object FullName, Length
