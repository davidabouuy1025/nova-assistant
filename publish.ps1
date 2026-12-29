# Tests and builds Nova, checks the signature, and puts the app file online for Obtainium to find.
#   .\publish.ps1 -Notes "What changed"            only tests and builds
#   .\publish.ps1 -Notes "What changed" -Upload    also puts it online, where anyone can download it
# Raise versionCode and versionName in app\build.gradle.kts first. Only the app file is uploaded, never the code.
param([Parameter(Mandatory = $true)][string]$Notes, [switch]$Upload, [string]$Repo = "nova-releases")
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot
$signature = "c26e2ea9a61e2ec9c4d7b5f38f7ad51308408d5eb29abf4e7fdcbbf98e789a14"

if (-not (Test-Path "..\nova-signing\signing.properties")) { throw "The nova-signing folder is missing. Phones would refuse this update, so nothing was built." }
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr" }
$version = [regex]::Match((Get-Content app\build.gradle.kts -Raw), 'versionName = "([^"]+)"').Groups[1].Value

if ($Upload) {
    if (-not (Get-Command gh -ErrorAction SilentlyContinue)) { throw "GitHub's command line tool (gh) isn't installed." }
    $owner = gh api user --jq .login
    if ($LASTEXITCODE -ne 0) { throw "Not signed in to GitHub. Run: gh auth login" }
    $tags = gh release list --repo "$owner/$Repo" --limit 100 --json tagName --jq ".[].tagName"
    if ($LASTEXITCODE -ne 0) { throw "Couldn't read $owner/$Repo on GitHub." }
    if ($tags -contains "v$version") { throw "Version $version is already online. Raise versionCode and versionName first." }
}

.\gradlew.bat -q testDebugUnitTest assembleRelease
if ($LASTEXITCODE -ne 0) { throw "The tests or the build failed, so nothing was uploaded." }

$apk = "Nova-$version.apk"
Copy-Item app\build\outputs\apk\release\app-release.apk $apk -Force
$signer = Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\build-tools\*\apksigner.bat" | Sort-Object FullName | Select-Object -Last 1
$certificate = (& $signer.FullName verify --print-certs $apk) -join "`n"
if ($LASTEXITCODE -ne 0 -or $certificate -notmatch $signature) { throw "$apk isn't signed with Nova's own key, so nothing was uploaded." }
Write-Host "$apk is built, tested and signed."

if (-not $Upload) { Write-Host "Nothing was uploaded. Add -Upload to put it online."; exit }
$file = New-TemporaryFile
try {
    [IO.File]::WriteAllText($file.FullName, $Notes)
    gh release create "v$version" $apk --repo "$owner/$Repo" --title "Nova $version" --notes-file $file.FullName
    if ($LASTEXITCODE -ne 0) { throw "The upload failed." }
} finally { Remove-Item $file.FullName }
Write-Host "Nova $version is online. Obtainium will find it at its next check."
