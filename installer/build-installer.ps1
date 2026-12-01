<#
.SYNOPSIS
  Builds the Windows installer (out\installer\ServerHaven-<version>.msi), or with -AppImageOnly just the installed program
  folder (out\installer\app-image), which needs no extra tools.

.DESCRIPTION
  The installer carries its own Java runtime, so the program always runs on the Java it was built for and nothing has to be
  installed or kept up to date separately. The runtime holds every standard Java module (not just the ones the window needs)
  because Server Haven also uses it to run Minecraft servers. The installer puts Server Haven in Program Files, adds a
  Start menu entry and a desktop shortcut (both can be unticked while installing) and registers an uninstaller.

  Needs JDK 26 or newer (javac, jar, jlink, jpackage). Making the .msi itself also needs the WiX Toolset, which jpackage
  looks for on the PATH (WiX 3.x: candle.exe and light.exe; WiX 4 or newer: wix.exe).

  Releasing a new version (see installer\RELEASING.md): change src\serverhaven\core\version.txt, run this script, and attach the
  .msi to a GitHub release tagged v<version>. Copies of Server Haven that are already installed find that release by
  themselves (Check for updates, and once a day at startup) and install it over the old version.

.EXAMPLE
  .\installer\build-installer.ps1
#>
param(
    # Three numbers, e.g. 1.2.0. Left out, it is the number in src\serverhaven\core\version.txt.
    [string]$Version = '',
    [string]$JdkHome = '',
    # A folder holding WiX 3 (candle.exe and light.exe) or WiX 4+ (wix.exe) when it isn't on the PATH.
    [string]$WixDir = '',
    [switch]$AppImageOnly
)
$ErrorActionPreference = 'Stop'

# Keep this the same in every release: it is how Windows knows a newer installer replaces an older install.
$UpgradeUuid = '41e8c323-b6d8-4e5b-8cf9-6af98907027d'
$AppName = 'Server Haven'

$root = Split-Path $PSScriptRoot -Parent
$src = Join-Path $root 'src'
$outDir = Join-Path $root 'out\installer'
$work = Join-Path $outDir 'work'

# --- the version --------------------------------------------------------------------------------------------------------
# version.txt is the one place the version lives. The installer, the jar and the program's own idea of its version all come
# from it, so they can't disagree (the program compares its version with the newest release on GitHub to decide whether
# there is an update).
$versionFile = Join-Path $src 'serverhaven\core\version.txt'
$fileVersion = (Get-Content $versionFile -Raw).Trim()
if (-not $Version) { $Version = $fileVersion }
# Windows Installer only tells versions apart by their first three numbers (up to 255, 255 and 65535), so only three are accepted.
if ($Version -notmatch '^\d{1,3}\.\d{1,3}\.\d{1,5}$' -or [int]($Version.Split('.')[0]) -gt 255 -or [int]($Version.Split('.')[1]) -gt 255 -or [int]($Version.Split('.')[2]) -gt 65535) {
    throw "The version '$Version' isn't three numbers like 1.2.0 (the first two at most 255, the last at most 65535)."
}
if ($Version -ne $fileVersion) {
    Write-Warning "version.txt says $fileVersion but this build is $Version. Change version.txt too, or the next build from the source will report $fileVersion."
}

# --- find a JDK ---------------------------------------------------------------------------------------------------------
function Test-Jdk([string]$dir) {
    return $dir -and (Test-Path (Join-Path $dir 'bin\jpackage.exe')) -and (Test-Path (Join-Path $dir 'bin\javac.exe'))
}
if (-not $JdkHome) {
    $candidates = @($env:JAVA_HOME)
    $candidates += Get-ChildItem (Join-Path $env:USERPROFILE '.jdks') -Directory -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending | ForEach-Object { $_.FullName }
    $JdkHome = $candidates | Where-Object { Test-Jdk $_ } | Select-Object -First 1
}
if (-not (Test-Jdk $JdkHome)) {
    throw "No JDK found. Pass -JdkHome <folder of a JDK 26 or newer> (it must contain bin\javac.exe and bin\jpackage.exe)."
}
$release = Get-Content (Join-Path $JdkHome 'release') | Where-Object { $_ -match '^JAVA_VERSION=' }
$major = [int](($release -replace '^JAVA_VERSION="?', '') -split '[.+"-]')[0]
if ($major -lt 26) {
    throw "The JDK at $JdkHome is Java $major; Server Haven is built with Java 26 or newer."
}
$bin = Join-Path $JdkHome 'bin'
"Using the JDK at $JdkHome (Java $major)"

function Invoke-Tool([string]$exe, [string[]]$arguments) {
    & $exe @arguments
    if ($LASTEXITCODE -ne 0) {
        throw "$(Split-Path $exe -Leaf) failed with exit code $LASTEXITCODE"
    }
}

# --- start clean --------------------------------------------------------------------------------------------------------
if (Test-Path $work) { Remove-Item $work -Recurse -Force }
New-Item -ItemType Directory -Force "$work\classes", "$work\input" | Out-Null

# --- the program ---------------------------------------------------------------------------------------------------------
"Compiling..."
$sources = Get-ChildItem $src -Recurse -Filter *.java | ForEach-Object { $_.FullName }
Invoke-Tool "$bin\javac.exe" (@('-encoding', 'UTF-8', '-d', "$work\classes") + $sources)
Get-ChildItem $src -Recurse -File | Where-Object { $_.Extension -ne '.java' } | ForEach-Object {
    $dest = Join-Path "$work\classes" $_.FullName.Substring($src.Length + 1)
    New-Item -ItemType Directory -Force (Split-Path $dest) | Out-Null
    Copy-Item $_.FullName $dest
}
# The program reads its version from the jar when it isn't run by the installed launcher: make that the one being built.
[System.IO.File]::WriteAllText("$work\classes\serverhaven\core\version.txt", "$Version`n", (New-Object System.Text.UTF8Encoding($false)))
Invoke-Tool "$bin\jar.exe" @('--create', '--file', "$work\input\ServerHaven.jar", '--main-class', 'Main', '-C', "$work\classes", '.')

# --- the icon ------------------------------------------------------------------------------------------------------------
"Making the icon..."
Invoke-Tool "$bin\java.exe" @("$PSScriptRoot\MakeIcon.java", "$src\serverhaven\ui\logo.png", "$work\ServerHaven.ico")

# --- the Java runtime that ships with it ---------------------------------------------------------------------------------
# Every module a normal Java runtime has, minus the developer tools. Minecraft servers (and the Forge and Fabric installers)
# run on this runtime when its version fits, and they need more than the window does (java.sql, zip file systems, TLS
# curves, ...), so nothing is trimmed to what the window alone uses.
"Building the Java runtime..."
$modules = @(
    'java.se', 'jdk.accessibility', 'jdk.attach', 'jdk.charsets', 'jdk.crypto.cryptoki', 'jdk.crypto.ec', 'jdk.crypto.mscapi',
    'jdk.dynalink', 'jdk.httpserver', 'jdk.jartool', 'jdk.jcmd', 'jdk.jdwp.agent', 'jdk.jfr', 'jdk.localedata', 'jdk.management',
    'jdk.management.agent', 'jdk.management.jfr', 'jdk.naming.dns', 'jdk.naming.rmi', 'jdk.net', 'jdk.nio.mapmode', 'jdk.sctp',
    'jdk.security.auth', 'jdk.security.jgss', 'jdk.unsupported', 'jdk.unsupported.desktop', 'jdk.xml.dom', 'jdk.zipfs'
) -join ','
Invoke-Tool "$bin\jlink.exe" @('--add-modules', $modules, '--output', "$work\runtime", '--strip-debug', '--no-header-files',
    '--no-man-pages', '--compress', 'zip-6')

# --- the installer -------------------------------------------------------------------------------------------------------
$common = @(
    '--name', $AppName,
    '--app-version', $Version,
    '--vendor', 'Server Haven',
    '--description', 'Build, run and manage Minecraft servers from one window',
    '--icon', "$work\ServerHaven.ico",
    '--input', "$work\input",
    '--main-jar', 'ServerHaven.jar',
    '--main-class', 'Main',
    '--runtime-image', "$work\runtime"
)
if ($AppImageOnly) {
    $dest = Join-Path $outDir 'app-image'
    if (Test-Path $dest) { Remove-Item $dest -Recurse -Force }
    New-Item -ItemType Directory -Force $dest | Out-Null
    "Packaging the program folder..."
    Invoke-Tool "$bin\jpackage.exe" (@('--type', 'app-image', '--dest', $dest) + $common)
    "Done: $dest\$AppName\$AppName.exe"
    return
}

if ($WixDir) {
    if (-not (Test-Path $WixDir)) { throw "The WiX folder $WixDir doesn't exist." }
    $env:PATH = "$WixDir;$env:PATH"
}
"Packaging the installer..."
$msiDir = Join-Path $work 'msi'
New-Item -ItemType Directory -Force $msiDir | Out-Null
Invoke-Tool "$bin\jpackage.exe" (@('--type', 'msi', '--dest', $msiDir,
        '--win-menu', '--win-menu-group', $AppName,
        '--win-shortcut', '--win-shortcut-prompt',
        '--win-dir-chooser',
        '--win-upgrade-uuid', $UpgradeUuid) + $common)
$built = Get-ChildItem $msiDir -Filter *.msi | Select-Object -First 1
$final = Join-Path $outDir "ServerHaven-$Version.msi"
Move-Item $built.FullName $final -Force
"Done: $final ({0:N1} MB)" -f ((Get-Item $final).Length / 1MB)
"To publish it so installed copies can update: tag v$Version and attach that file to the release (installer\RELEASING.md)."
