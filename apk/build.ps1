# Builds the What's On Android TV app (no Gradle): aapt2 -> javac -> d8 -> zipalign -> apksigner.
# Output: whats-on\apk\build\whats-on.apk
param([string]$Server, [string]$Tools = $env:WHATSON_TOOLS)
$ErrorActionPreference = 'Continue'   # native tools write notes to stderr; failures are caught via $LASTEXITCODE
$app   = $PSScriptRoot
if (-not $Server) { throw 'Say where your server is: build.ps1 -Server http://your-server:8787' }
# folder holding jdk\ and sdk\ (build-tools 34.0.0, platforms\android-34)
$root  = if ($Tools) { $Tools } else { "$PSScriptRoot\..\android-build" }
$pass  = if ($env:WHATSON_KEYPASS) { $env:WHATSON_KEYPASS } else { 'changeit' }
$jh    = (Get-ChildItem "$root\jdk" -Directory | Select-Object -First 1).FullName
$bt    = "$root\sdk\build-tools\34.0.0"
$aj    = "$root\sdk\platforms\android-34\android.jar"
$out   = "$app\build"
$keys  = "$root\keys"
$env:JAVA_HOME = $jh
Add-Type -AssemblyName System.Drawing
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Force $out, "$out\classes", "$out\dex", "$app\assets", "$app\res\drawable", $keys | Out-Null

# --- page bundled into the app ---
Remove-Item "$app\assets" -Recurse -Force -ErrorAction SilentlyContinue   # native app: no bundled web page

# --- icons (generated once) ---
function New-Png($path, $w, $h, [scriptblock]$draw) {
  $bmp = New-Object System.Drawing.Bitmap $w, $h
  $g = [System.Drawing.Graphics]::FromImage($bmp)
  $g.SmoothingMode = 'AntiAlias'; $g.TextRenderingHint = 'AntiAliasGridFit'
  & $draw $g $w $h
  $g.Dispose(); $bmp.Save($path, [System.Drawing.Imaging.ImageFormat]::Png); $bmp.Dispose()
}
if (-not (Test-Path "$app\res\drawable\banner.png")) {
  New-Png "$app\res\drawable\banner.png" 320 180 {
    param($g,$w,$h)
    $g.Clear([System.Drawing.ColorTranslator]::FromHtml('#0B0D12'))
    $acc = New-Object System.Drawing.SolidBrush ([System.Drawing.ColorTranslator]::FromHtml('#FFB347'))
    $g.FillRectangle($acc, 0, 0, 12, $h)
    $f1 = New-Object System.Drawing.Font 'Segoe UI', 40, ([System.Drawing.FontStyle]::Bold), 'Pixel'
    $f2 = New-Object System.Drawing.Font 'Segoe UI', 15, ([System.Drawing.FontStyle]::Regular), 'Pixel'
    $g.DrawString("What's On", $f1, [System.Drawing.Brushes]::White, 34, 50)
    $g.DrawString('Netflix  Prime  Stan  Binge', $f2, (New-Object System.Drawing.SolidBrush ([System.Drawing.ColorTranslator]::FromHtml('#9AA3B2'))), 36, 112)
  }
}
if (-not (Test-Path "$app\res\drawable\icon.png")) {
  New-Png "$app\res\drawable\icon.png" 192 192 {
    param($g,$w,$h)
    $g.Clear([System.Drawing.ColorTranslator]::FromHtml('#0B0D12'))
    $acc = New-Object System.Drawing.SolidBrush ([System.Drawing.ColorTranslator]::FromHtml('#FFB347'))
    $g.FillEllipse($acc, 16, 16, 160, 160)
    $f = New-Object System.Drawing.Font 'Segoe UI', 84, ([System.Drawing.FontStyle]::Bold), 'Pixel'
    $sf = New-Object System.Drawing.StringFormat; $sf.Alignment = 'Center'; $sf.LineAlignment = 'Center'
    $g.DrawString('W', $f, (New-Object System.Drawing.SolidBrush ([System.Drawing.ColorTranslator]::FromHtml('#0B0D12'))), (New-Object System.Drawing.RectangleF 0,4,$w,$h), $sf)
  }
}

# --- resources + manifest -> base.apk ---
& "$bt\aapt2.exe" compile --dir "$app\res" -o "$out\res.zip"
if ($LASTEXITCODE) { throw 'aapt2 compile failed' }
& "$bt\aapt2.exe" link -o "$out\base.apk" -I $aj --manifest "$app\AndroidManifest.xml" `
  --min-sdk-version 26 --target-sdk-version 34 --version-code 1 --version-name 1.0 "$out\res.zip"
if ($LASTEXITCODE) { throw 'aapt2 link failed' }

# --- java -> dex ---
Copy-Item "$app\src" "$out\src" -Recurse
$main = "$out\src\com\example\whatson\MainActivity.java"
[IO.File]::WriteAllText($main, [IO.File]::ReadAllText($main).Replace('http://YOUR-SERVER:8787', $Server.TrimEnd('/')))
$src = (Get-ChildItem "$out\src" -Recurse -Filter *.java).FullName
& "$jh\bin\javac.exe" -encoding UTF-8 --release 8 -Xlint:-options -d "$out\classes" -cp $aj $src
if ($LASTEXITCODE) { throw 'javac failed' }
$cls = (Get-ChildItem "$out\classes" -Recurse -Filter *.class).FullName
& "$bt\d8.bat" --lib $aj --release --min-api 26 --output "$out\dex" $cls
if ($LASTEXITCODE) { throw 'd8 failed' }

# --- add classes.dex to the apk ---
$zip = [System.IO.Compression.ZipFile]::Open("$out\base.apk", 'Update')
[void][System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$out\dex\classes.dex", 'classes.dex')
$zip.Dispose()

# --- align + sign ---
& "$bt\zipalign.exe" -f -p 4 "$out\base.apk" "$out\aligned.apk"
if ($LASTEXITCODE) { throw 'zipalign failed' }
$ks = "$keys\whatson.keystore"
if (-not (Test-Path $ks)) {
  & "$jh\bin\keytool.exe" -genkeypair -keystore $ks -alias whatson -keyalg RSA -keysize 2048 -validity 10000 `
    -storepass $pass -keypass $pass -dname 'CN=What''s On local build' 2>&1 | Out-Null
}
& "$bt\apksigner.bat" sign --ks $ks --ks-key-alias whatson --ks-pass "pass:$pass" --key-pass "pass:$pass" `
  --out "$out\whats-on.apk" "$out\aligned.apk"
if ($LASTEXITCODE) { throw 'apksigner failed' }
& "$bt\apksigner.bat" verify --print-certs "$out\whats-on.apk" | Select-Object -First 2
"BUILT: $out\whats-on.apk  ({0:N0} bytes)" -f (Get-Item "$out\whats-on.apk").Length
