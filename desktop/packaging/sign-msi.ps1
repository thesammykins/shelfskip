# Run only on the release owner's disposable Windows signing host.
#Requires -Version 7.4
[CmdletBinding(DefaultParameterSetName='Verify')]
param(
    [Parameter(Mandatory, ParameterSetName='Payload')][string]$SignPayload,
    [Parameter(Mandatory, ParameterSetName='Installer')][string]$SignInstaller,
    [Parameter(Mandatory, ParameterSetName='Verify')][string[]]$Verify,
    [Parameter(Mandatory, ParameterSetName='Verify')][ValidatePattern('^\d+\.\d+\.\d+$')][string]$Version,
    [Parameter(Mandatory)][string]$Publisher,
    [Parameter(Mandatory)][ValidatePattern('^[0-9a-fA-F]{40}$')][string]$Thumbprint,
    [Parameter(Mandatory, ParameterSetName='Payload')]
    [Parameter(Mandatory, ParameterSetName='Installer')][uri]$TimestampUrl,
    [Parameter(Mandatory, ParameterSetName='Payload')]
    [Parameter(Mandatory, ParameterSetName='Installer')][hashtable]$ExpectedHash,
    [Parameter(Mandatory, ParameterSetName='Payload')]
    [Parameter(Mandatory, ParameterSetName='Installer')][string]$OutputDirectory,
    [string]$SignTool = 'signtool.exe'
)

$ErrorActionPreference = 'Stop'
if ($PSCmdlet.ParameterSetName -ne 'Verify' -and
    (!$TimestampUrl.IsAbsoluteUri -or $TimestampUrl.Scheme -ne 'https' -or $TimestampUrl.UserInfo)) {
    throw 'Supply the approved HTTPS RFC 3161 timestamp URL without credentials.'
}
$paths = switch ($PSCmdlet.ParameterSetName) {
    'Payload' { 'Shelfskip.exe', 'libmpv-2.dll', 'vulkan-1.dll' | ForEach-Object { Join-Path $SignPayload $_ } }
    'Installer' {
        if ($SignInstaller -notlike '*.msi') { throw 'Expected an MSI.' }
        $SignInstaller
    }
    'Verify' { $Verify }
}
$paths = @($paths | ForEach-Object { (Resolve-Path -LiteralPath $_).Path })
if ($PSCmdlet.ParameterSetName -eq 'Verify') {
    $player = @($paths | Where-Object { [IO.Path]::GetFileName($_) -eq 'Shelfskip.exe' })
    $names = @($paths | ForEach-Object { [IO.Path]::GetFileName($_) })
    if ($paths.Count -ne 4 -or $player.Count -ne 1 -or @($names -like '*.msi').Count -ne 1 -or
        'libmpv-2.dll' -notin $names -or 'vulkan-1.dll' -notin $names) {
        throw 'Supply the final MSI and all three installed PE files.'
    }
    $file = [Diagnostics.FileVersionInfo]::GetVersionInfo($player[0])
    $actual = '{0}.{1}.{2}.{3}' -f $file.FileMajorPart, $file.FileMinorPart, $file.FileBuildPart, $file.FilePrivatePart
    if ($actual -ne "$Version.0") { throw "Installed Shelfskip.exe version $actual does not match $Version.0." }
}
$temporary = $null
try {
    if ($PSCmdlet.ParameterSetName -ne 'Verify') {
        if ($ExpectedHash.Count -ne $paths.Count -or (Test-Path -LiteralPath $OutputDirectory)) {
            throw 'Supply exactly one reviewed SHA-256 per input and a new output directory.'
        }
        # Use the Windows signer's private user temp directory, on a trusted host.
        $temporary = [IO.Directory]::CreateTempSubdirectory('shelfskip-sign-')
        $paths = @(foreach ($source in $paths) {
            $name = [IO.Path]::GetFileName($source)
            $expected = $ExpectedHash[$name]
            if ($expected -isnot [string] -or $expected -notmatch '^[0-9a-fA-F]{64}$') {
                throw "Missing reviewed SHA-256 for $name."
            }
            $copy = Join-Path $temporary.FullName $name
            [IO.File]::Copy($source, $copy)
            if ((Get-FileHash -LiteralPath $copy -Algorithm SHA256).Hash -ne $expected) {
                throw "Pre-signing SHA-256 mismatch: $name"
            }
            $copy
        })
        $cert = Get-Item -LiteralPath "Cert:\CurrentUser\My\$Thumbprint"
        if (!$cert.HasPrivateKey -or $cert.Subject -cne $Publisher) {
            throw 'The approved publisher certificate or its private key is unavailable.'
        }
        foreach ($path in $paths) {
            & $SignTool sign /sha1 $Thumbprint /fd SHA256 /tr $TimestampUrl.AbsoluteUri /td SHA256 $path
            if ($LASTEXITCODE -ne 0) { throw "Signing or RFC 3161 timestamping failed: $path" }
        }
    }
    foreach ($path in $paths) {
        & $SignTool verify /pa /all /tw /v $path
        if ($LASTEXITCODE -ne 0) { throw "Signature verification failed: $path" }
        $signature = Get-AuthenticodeSignature -LiteralPath $path
        if ($signature.Status -ne 'Valid' -or !$signature.TimeStamperCertificate -or
            $signature.SignerCertificate.Thumbprint -ne $Thumbprint -or
            $signature.SignerCertificate.Subject -cne $Publisher) {
            throw "Missing trust, timestamp, or approved publisher: $path"
        }
    }
    if ($temporary) {
        $destination = New-Item -ItemType Directory -Path $OutputDirectory
        $paths = @(foreach ($path in $paths) {
            $copy = Join-Path $destination.FullName ([IO.Path]::GetFileName($path))
            [IO.File]::Copy($path, $copy)
            $copy
        })
    }
    foreach ($path in $paths) { Get-FileHash -LiteralPath $path -Algorithm SHA256 }
} finally {
    if ($temporary) { $temporary.Delete($true) }
}
