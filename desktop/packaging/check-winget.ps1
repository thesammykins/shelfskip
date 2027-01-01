[CmdletBinding(DefaultParameterSetName = 'Release')]
param(
    [Parameter(Mandatory)] [string] $Installer,
    [Parameter(Mandatory, ParameterSetName = 'Preview')] [switch] $Preview,
    [Parameter(Mandatory, ParameterSetName = 'Release')] [string] $ReleaseReceipt,
    [Parameter(Mandatory, ParameterSetName = 'Release')] [string] $OutputDirectory
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
if (!$IsWindows -or [Runtime.InteropServices.RuntimeInformation]::OSArchitecture -ne 'X64') {
    throw 'Run on a disposable Windows x64 machine using PowerShell 7.'
}

function FileHash([string] $Path) { (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash }

function CheckHash([string] $Path, [string] $Expected) {
    if ($Expected -notmatch '^[a-fA-F0-9]{64}$' -or (FileHash $Path) -ne $Expected) {
        throw "SHA-256 mismatch: $Path"
    }
}

function CheckPE([string] $Path) {
    $reader = [IO.BinaryReader]::new([IO.File]::OpenRead($Path))
    try {
        if ($reader.ReadUInt16() -ne 0x5a4d) { throw "Missing MZ header: $Path" }
        $reader.BaseStream.Position = 0x3c
        $offset = $reader.ReadUInt32()
        $reader.BaseStream.Position = $offset
        if ($reader.ReadUInt32() -ne 0x4550 -or $reader.ReadUInt16() -ne 0x8664) {
            throw "Not an x64 Windows PE file: $Path"
        }
    } finally { $reader.Dispose() }
    if (!$Preview) {
        $signature = Get-AuthenticodeSignature -LiteralPath $Path
        if ($signature.Status -ne 'Valid' -or $signature.SignatureType -ne 'Authenticode' -or
            $signature.SignerCertificate.Thumbprint -ne $receipt.signerThumbprint -or !$signature.TimeStamperCertificate) {
            throw "Expected a trusted timestamped Authenticode signature from the approved signer: $Path"
        }
    }
}

function RunSilent([string] $Path) {
    $process = Start-Process -FilePath $Path -ArgumentList '/S' -PassThru -Wait
    if ($process.ExitCode -ne 0) { throw "$Path /S exited $($process.ExitCode)" }
}

function PublicHttps([string] $Value) {
    $uri = [uri] $Value
    if (!$uri.IsAbsoluteUri -or $uri.Scheme -ne 'https' -or $uri.IsLoopback -or
        $uri.UserInfo -or $uri.Query -or $uri.Fragment -or $uri.HostNameType -ne 'Dns' -or !$uri.Host.Contains('.')) {
        throw 'Use a stable, public HTTPS URL without credentials, query strings or fragments.'
    }
    $uri
}

$Installer = (Resolve-Path -LiteralPath $Installer).ProviderPath
$version = [regex]::Match((Get-Content -Raw -LiteralPath "$PSScriptRoot/../Cargo.toml"), '(?m)^version = "(0\.1\.(?:0|[1-9][0-9]*))"\r?$').Groups[1].Value
if (!$version) { throw 'Expected a Shelfskip 0.1.x Cargo version.' }
$suffix = if ($Preview) { '-unsigned' } else { '' }
$name = "Shelfskip-$version-windows-x64$suffix.exe"
if ([IO.Path]::GetFileName($Installer) -cne $name) { throw "Expected installer named $name." }

if ($Preview) {
    $checksum = (Get-Content -Raw -LiteralPath "$Installer.sha256").TrimEnd()
    if ($checksum -notmatch '^([a-fA-F0-9]{64})  (.+)$' -or $Matches[2] -cne $name) {
        throw 'Invalid installer checksum sidecar.'
    }
    CheckHash $Installer $Matches[1]
} else {
    if ($version -in '0.1.0', '0.1.1', '0.1.2', '0.1.3', '0.1.4', '0.1.5') { throw "$version is reserved for a private preview; use a fresh 0.1.x version." }
    $receipt = Get-Content -Raw -LiteralPath $ReleaseReceipt | ConvertFrom-Json
    if ($receipt.version -cne $version -or $receipt.sourceRevision -notmatch '^[a-fA-F0-9]{40}$' -or
        $receipt.packageId -cnotmatch '^[A-Za-z0-9][A-Za-z0-9-]{1,63}\.Shelfskip$' -or
        $receipt.signerThumbprint -notmatch '^[a-fA-F0-9]{40}$' -or !$receipt.publisher.Trim() -or
        $receipt.publisher -match '[\r\n\p{Cc}]') { throw 'Invalid approved release receipt.' }
    $revision = git -C $PSScriptRoot rev-parse HEAD
    if ($LASTEXITCODE -ne 0 -or $revision -ne $receipt.sourceRevision) { throw 'Checkout does not match the approved source revision.' }
    $changes = git -C $PSScriptRoot status --porcelain --untracked-files=no
    if ($LASTEXITCODE -ne 0 -or $changes) { throw 'Use a clean checkout of the approved source revision.' }
    CheckHash $Installer $receipt.installerSha256
    $url = PublicHttps $receipt.installerUrl
    $sourceUrl = PublicHttps $receipt.sourceUrl
    if ($url.AbsolutePath -cnotlike "*/$name") { throw 'Installer URL must name the exact versioned release asset.' }
    if (Test-Path -LiteralPath $OutputDirectory) { throw 'Use a new output directory; refusing to overwrite a prior manifest.' }
    $null = Get-Command winget -CommandType Application
}

CheckPE $Installer
$setupInfo = [Diagnostics.FileVersionInfo]::GetVersionInfo($Installer)
if ($setupInfo.ProductName -cne 'Shelfskip' -or $setupInfo.FileDescription -cne 'Shelfskip Setup' -or
    $setupInfo.FileVersion -cne $version -or
    "$($setupInfo.ProductMajorPart).$($setupInfo.ProductMinorPart).$($setupInfo.ProductBuildPart).$($setupInfo.ProductPrivatePart)" -ne "$version.0") {
    throw 'Installer version resource does not match the Shelfskip NSIS release.'
}

if (!$Preview) {
    $download = New-TemporaryFile
    try {
        Invoke-WebRequest -Uri $url -OutFile $download.FullName -TimeoutSec 180 -AllowInsecureRedirect:$false
        CheckHash $download.FullName $receipt.installerSha256
    } finally { Remove-Item -LiteralPath $download.FullName -Force }
}

$key = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\Shelfskip'
$installDir = Join-Path $env:LOCALAPPDATA 'Programs/Shelfskip'
$uninstaller = Join-Path $installDir 'Uninstall.exe'
if ((Test-Path -LiteralPath $key) -or (Test-Path -LiteralPath $installDir)) {
    throw 'Refusing to overwrite an existing Shelfskip installation; use a clean Windows x64 machine.'
}
RunSilent $Installer
$files = @('Shelfskip.exe', 'libmpv-2.dll', 'vulkan-1.dll', 'Uninstall.exe', 'Notices.txt')
$actual = @(Get-ChildItem -LiteralPath $installDir -Force | Select-Object -ExpandProperty Name)
if (Compare-Object $files $actual -CaseSensitive) { throw 'Installed payload does not match the expected Shelfskip files.' }
foreach ($file in $files | Where-Object { $_ -ne 'Notices.txt' }) {
    CheckPE (Join-Path $installDir $file)
}
$arp = Get-ItemProperty -LiteralPath $key
if ($arp.DisplayName -cne 'Shelfskip' -or $arp.DisplayVersion -cne $version -or
    $arp.UninstallString -ine ('"{0}"' -f $uninstaller)) { throw 'Unexpected per-user Apps & Features identity.' }
if ($Preview) {
    CheckHash (Join-Path $installDir 'libmpv-2.dll') '0cdea144d82472c0fa7b74e6184d30cbea123d2bcad9f4f8dec9bded4fccb62a'
    CheckHash (Join-Path $installDir 'vulkan-1.dll') 'b475e2b0f4ab0e15b9c3098feb433da68b27f1d898e1b47e049611f9ddf19c9e'
} else {
    CheckHash (Join-Path $installDir 'libmpv-2.dll') $receipt.libmpvSha256
    CheckHash (Join-Path $installDir 'vulkan-1.dll') $receipt.vulkanSha256
}
$notices = Get-Content -Raw -LiteralPath (Join-Path $installDir 'Notices.txt')
if (!$notices.Contains('libmpv (GPL-2.0-or-later) with FFmpeg') -or !$notices.Contains('Shelfskip desktop · GPL-3.0-or-later')) {
    throw 'Bundled licensing notices are missing.'
}
$mpvLog = New-TemporaryFile
try {
    $probe = Start-Process -FilePath (Join-Path $installDir 'Shelfskip.exe') -ArgumentList '--check-mpv' `
        -RedirectStandardOutput $mpvLog.FullName -PassThru -Wait
    $mpv = ([string](Get-Content -LiteralPath $mpvLog.FullName -Raw)).Trim()
    if ($probe.ExitCode -ne 0 -or $mpv -cne 'mpv v0.42.0-269-gafd386480') { throw "Unexpected libmpv runtime: $mpv" }
} finally { Remove-Item -LiteralPath $mpvLog.FullName -Force }
RunSilent $uninstaller
if ((Test-Path -LiteralPath $key) -or (Test-Path -LiteralPath $uninstaller)) { throw 'Silent uninstall left its registration or executable.' }
if ($Preview) { Write-Output 'Private installer verified; no WinGet manifest generated.'; return }

$parts = $receipt.packageId.Split('.')
$directory = Join-Path $OutputDirectory "manifests/$($parts[0].Substring(0, 1).ToLowerInvariant())/$($parts[0])/$($parts[1])/$version"
$null = New-Item -ItemType Directory -Path $directory -Force
$publisher = ConvertTo-Json -Compress -InputObject $receipt.publisher
$source = ConvertTo-Json -Compress -InputObject $sourceUrl.AbsoluteUri
$installerUrl = ConvertTo-Json -Compress -InputObject $url.AbsoluteUri
$hash = FileHash $Installer
$common = "PackageIdentifier: $($receipt.packageId)`nPackageVersion: '$version'"
$schema = 'https://aka.ms/winget-manifest'
@"
# yaml-language-server: `$schema=$schema.version.1.6.0.schema.json
$common
DefaultLocale: en-US
ManifestType: version
ManifestVersion: 1.6.0
"@ | Set-Content -LiteralPath (Join-Path $directory "$($receipt.packageId).yaml") -Encoding utf8
@"
# yaml-language-server: `$schema=$schema.defaultLocale.1.6.0.schema.json
$common
PackageLocale: en-US
Publisher: $publisher
PackageName: Shelfskip
License: GPL-3.0-or-later
LicenseUrl: https://www.gnu.org/licenses/gpl-3.0.html
PackageUrl: $source
ShortDescription: A desktop client for Plex and Jellyfin.
ManifestType: defaultLocale
ManifestVersion: 1.6.0
"@ | Set-Content -LiteralPath (Join-Path $directory "$($receipt.packageId).locale.en-US.yaml") -Encoding utf8
@"
# yaml-language-server: `$schema=$schema.installer.1.6.0.schema.json
$common
InstallerType: nullsoft
Scope: user
InstallModes:
- interactive
- silent
InstallerSwitches:
  Silent: /S
UpgradeBehavior: install
Installers:
- Architecture: x64
  InstallerUrl: $installerUrl
  InstallerSha256: $hash
  AppsAndFeaturesEntries:
  - DisplayName: Shelfskip
    DisplayVersion: '$version'
    ProductCode: Shelfskip
ManifestType: installer
ManifestVersion: 1.6.0
"@ | Set-Content -LiteralPath (Join-Path $directory "$($receipt.packageId).installer.yaml") -Encoding utf8
winget validate --manifest $directory
if ($LASTEXITCODE -ne 0) { throw "WinGet rejected $directory; do not submit it." }
Write-Output "Validated locally: $directory"
