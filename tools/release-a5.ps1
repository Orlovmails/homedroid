# Builds the APKs for a release of the Android 5.1 port and puts them, with SHA256SUMS, in dist/.
#
#   tools/release-a5.ps1
#
# Needs a release key (keystore.properties, or the HOMEDROID_KEYSTORE* variables) and the
# native binaries in app/src/main/jniLibs (native/build-all.sh, built in WSL). It refuses to build
# with the debug key, from a working tree with uncommitted changes, or when the tag
# v<versionName> is missing or points at another commit.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

$gradle = Get-Content app/build.gradle.kts -Raw
$version = [regex]::Match($gradle, 'versionName = "([^"]+)"').Groups[1].Value
if ($version -notmatch '-a5\.1(-r[1-9][0-9]*)?$') { throw "versionName '$version' is not a port version (2.0.1-a5.1, 2.0.1-a5.1-r2)" }

if (!(Test-Path keystore.properties) -and !$env:HOMEDROID_KEYSTORE) {
    throw 'No release key: create keystore.properties (see keystore.properties.example) or set HOMEDROID_KEYSTORE'
}
if (git status --porcelain --untracked-files=no) { throw 'Commit or set aside your changes first: a release is built from its tag' }
$tag = "v$version"
$tagged = git rev-parse -q --verify "refs/tags/$tag^{commit}" 2>$null
if (!$tagged) { throw "Tag $tag is missing: git tag $tag" }
if ($tagged -ne (git rev-parse HEAD)) { throw "Tag $tag points at another commit; check out the tag first" }

$abis = 'arm64-v8a', 'armeabi-v7a'
foreach ($abi in $abis) {
    foreach ($lib in 'libproot.so', 'libsetsid.so', 'libtoybox.so', 'libsshd.so', 'libcaddy.so', 'libtailscaled.so') {
        if (!(Test-Path "app/src/main/jniLibs/$abi/$lib")) { throw "app/src/main/jniLibs/$abi/$lib is missing: build the native binaries first" }
    }
}

if (!$env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr' }
if (!$env:ANDROID_HOME) { $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk" }
./gradlew assembleRelease --console=plain
if ($LASTEXITCODE -ne 0) { throw 'assembleRelease failed' }

$apksigner = Get-ChildItem "$env:ANDROID_HOME/build-tools/*/apksigner.bat" | Sort-Object FullName | Select-Object -Last 1
New-Item -ItemType Directory -Force dist | Out-Null
Remove-Item dist/* -Force -ErrorAction SilentlyContinue
foreach ($abi in $abis + 'universal') {
    $src = "app/build/outputs/apk/release/app-$abi-release.apk"
    $certs = & $apksigner.FullName verify --print-certs $src
    if ($LASTEXITCODE -ne 0) { throw "$src is not signed correctly" }
    if ($certs -match 'CN=Android Debug') { throw "$src is signed with the debug key" }
    Copy-Item $src "dist/homedroid-$version-$abi.apk"
}
Push-Location dist
try {
    # LF line ends, so sha256sum -c on Linux and macOS reads the names without a trailing CR.
    $lines = Get-ChildItem *.apk | Sort-Object Name | ForEach-Object {
        "$((Get-FileHash $_.Name -Algorithm SHA256).Hash.ToLower())  $($_.Name)"
    }
    [IO.File]::WriteAllText((Join-Path (Get-Location) 'SHA256SUMS'), (($lines -join "`n") + "`n"))
} finally { Pop-Location }
Get-ChildItem dist | Format-Table Name, Length
Write-Host "Upload with: gh release create $tag dist/* --title 'Homedroid $version' --notes-file <notes.md>"
