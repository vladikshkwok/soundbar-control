# Сборка APK саундбар-клиента без Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
# Требования: JDK (javac, keytool), Android SDK с build-tools и platform, python в PATH.
[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
$root = $PSScriptRoot
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
$buildTools = "$sdk\build-tools\36.0.0"
$platformJar = "$sdk\platforms\android-35\android.jar"
$build = Join-Path $root "build"
$sourceRoot = "$root\app\src\main"

if (-not (Test-Path $platformJar)) { throw "Нет android.jar: $platformJar" }
if (-not (Test-Path $buildTools)) { throw "Нет build-tools: $buildTools" }

Remove-Item -Recurse -Force $build -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Path $build, "$build\gen", "$build\classes", "$build\dex" | Out-Null

# 1. Ресурсы и манифест.
& "$buildTools\aapt2.exe" compile --dir "$sourceRoot\res" -o "$build\res.zip"
if ($LASTEXITCODE) { throw "aapt2 compile failed" }

& "$buildTools\aapt2.exe" link "$build\res.zip" `
    --manifest "$sourceRoot\AndroidManifest.xml" `
    -I $platformJar `
    --java "$build\gen" `
    --min-sdk-version 23 `
    --target-sdk-version 35 `
    -o "$build\app.unsigned.apk"
if ($LASTEXITCODE) { throw "aapt2 link failed" }

# 2. Компиляция Java.
$sources = Get-ChildItem -Recurse -Path "$sourceRoot\java", "$build\gen" -Filter *.java | ForEach-Object { $_.FullName }
& javac -encoding UTF-8 --release 17 -cp $platformJar -d "$build\classes" $sources
if ($LASTEXITCODE) { throw "javac failed" }

# 3. Дализинг (dex).
$classFiles = Get-ChildItem -Recurse -Path "$build\classes" -Filter *.class | ForEach-Object { $_.FullName }
& "$buildTools\d8.bat" --release --min-api 23 --lib $platformJar --output "$build\dex" $classFiles
if ($LASTEXITCODE) { throw "d8 failed" }

# 4. classes.dex внутрь APK.
$inject = @'
import sys, zipfile
src, dex, out = sys.argv[1], sys.argv[2], sys.argv[3]
with zipfile.ZipFile(src) as zin, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zout:
    for info in zin.infolist():
        zout.writestr(info, zin.read(info.filename))
    zout.writestr("classes.dex", open(dex, "rb").read())
'@
$inject | python - "$build\app.unsigned.apk" "$build\dex\classes.dex" "$build\app.withdex.apk"
if ($LASTEXITCODE) { throw "dex injection failed" }

# 5. Выравнивание и подпись debug-ключом.
& "$buildTools\zipalign.exe" -f 4 "$build\app.withdex.apk" "$build\app.aligned.apk"
if ($LASTEXITCODE) { throw "zipalign failed" }

$keystore = Join-Path $root "debug.keystore"
if (-not (Test-Path $keystore)) {
    & keytool -genkeypair -keystore $keystore -storepass android -keypass android `
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 `
        -dname "CN=Android Debug,O=Android,C=US"
    if ($LASTEXITCODE) { throw "keytool failed" }
}

$apk = Join-Path $root "soundbar-control.apk"
& "$buildTools\apksigner.bat" sign --ks $keystore --ks-pass pass:android --key-pass pass:android `
    --ks-key-alias androiddebugkey --out $apk "$build\app.aligned.apk"
if ($LASTEXITCODE) { throw "apksigner failed" }

& "$buildTools\apksigner.bat" verify $apk
if ($LASTEXITCODE) { throw "apksigner verify failed" }

Write-Host "OK: $apk"