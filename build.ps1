# Compila Videos.apk sin Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner
param(
    [Parameter(Mandatory = $true)][string]$Jdk,         # carpeta del JDK (contiene bin\java.exe)
    [Parameter(Mandatory = $true)][string]$BuildTools,  # carpeta con aapt2.exe, d8.bat, zipalign.exe, apksigner.bat
    [Parameter(Mandatory = $true)][string]$AndroidJar   # ruta a android.jar
)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$out = Join-Path $root 'build'
$env:JAVA_HOME = $Jdk
$env:PATH = "$Jdk\bin;$env:PATH"

if (Test-Path $out) { cmd /c rd /s /q "\\?\$out" }
New-Item -ItemType Directory -Force "$out\res", "$out\gen", "$out\classes", "$out\dex" | Out-Null

function Invoke-Step($exe, [string[]]$argv) {
    $ErrorActionPreference = 'Continue'
    & $exe @argv
    if ($LASTEXITCODE -ne 0) { throw "Falló: $exe $($argv -join ' ')" }
}

Write-Host '== aapt2 compile'
Invoke-Step "$BuildTools\aapt2.exe" @('compile', '--dir', "$root\res", '-o', "$out\res\res.zip")

Write-Host '== aapt2 link'
Invoke-Step "$BuildTools\aapt2.exe" @('link', '-I', $AndroidJar, '--manifest', "$root\AndroidManifest.xml",
    '--java', "$out\gen", '--auto-add-overlay', '-o', "$out\base.apk", "$out\res\res.zip")

Write-Host '== librerías'
# Librerías de terceros (libs\*.jar). Se quitan META-INF (firmas y clases "multi-release" duplicadas)
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
New-Item -ItemType Directory -Force "$out\libs" | Out-Null
$libJars = @()
foreach ($jar in @(Get-ChildItem "$root\libs" -Filter *.jar -ErrorAction SilentlyContinue)) {
    $dst = "$out\libs\$($jar.Name)"
    $zin = [IO.Compression.ZipFile]::OpenRead($jar.FullName)
    $zout = [IO.Compression.ZipFile]::Open($dst, 'Create')
    foreach ($e in $zin.Entries) {
        if ($e.FullName.StartsWith('META-INF/') -or -not $e.FullName.EndsWith('.class')) { continue }
        $ne = $zout.CreateEntry($e.FullName)
        $s = $e.Open(); $d = $ne.Open(); $s.CopyTo($d); $d.Dispose(); $s.Dispose()
    }
    $zout.Dispose(); $zin.Dispose()
    $libJars += $dst
}

Write-Host '== javac'
$sources = @(Get-ChildItem "$root\src", "$out\gen" -Recurse -Filter *.java | ForEach-Object FullName)
$cp = (@($AndroidJar) + $libJars) -join ';'
Invoke-Step "$Jdk\bin\javac.exe" (@('--release', '8', '-Xlint:-options', '-encoding', 'UTF-8',
    '-classpath', $cp, '-d', "$out\classes") + $sources)

Write-Host '== d8'
# Las clases van en un .jar: con rutas largas la lista superaría el límite de la línea de comandos de Windows
Invoke-Step "$Jdk\bin\jar.exe" @('cf', "$out\classes.jar", '-C', "$out\classes", '.')
Invoke-Step "$BuildTools\d8.bat" (@('--release', '--min-api', '33', '--lib', $AndroidJar, '--output', "$out\dex",
    "$out\classes.jar") + $libJars)

Write-Host '== empaquetar'
Invoke-Step "$Jdk\bin\java.exe" @("$root\tools\AddDex.java", "$out\base.apk", "$out\dex", "$out\unaligned.apk")
Invoke-Step "$BuildTools\zipalign.exe" @('-f', '-P', '16', '4', "$out\unaligned.apk", "$out\aligned.apk")

Write-Host '== firmar'
# La clave de firma y su contraseña viven solo en keystore\ (excluida de git). Si no existen, se crean
# con una contraseña aleatoria. Ojo: un APK firmado con otra clave no se instala encima del anterior.
$ks = Join-Path $root 'keystore\videos.jks'
$pwFile = Join-Path $root 'keystore\password.txt'
New-Item -ItemType Directory -Force (Split-Path $ks) | Out-Null
if (-not (Test-Path $pwFile)) {
    if (Test-Path $ks) { throw "Falta keystore\password.txt con la contraseña de keystore\videos.jks" }
    $bytes = New-Object byte[] 18
    [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    [IO.File]::WriteAllText($pwFile, [Convert]::ToBase64String($bytes))
}
$pw = ([IO.File]::ReadAllText($pwFile)).Trim()
if (-not (Test-Path $ks)) {
    Invoke-Step "$Jdk\bin\keytool.exe" @('-genkeypair', '-keystore', $ks, '-storepass', $pw, '-keypass', $pw,
        '-alias', 'videos', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000', '-dname', 'CN=Video')
}
$env:VIDEO_KS_PASS = $pw
Invoke-Step "$BuildTools\apksigner.bat" @('sign', '--ks', $ks, '--ks-pass', 'env:VIDEO_KS_PASS', '--ks-key-alias', 'videos',
    '--out', "$out\Videos.apk", "$out\aligned.apk")
Remove-Item Env:\VIDEO_KS_PASS
Invoke-Step "$BuildTools\apksigner.bat" @('verify', "$out\Videos.apk")
Write-Host "OK -> $out\Videos.apk"
