param([Parameter(Mandatory = $true)][string]$File)
$ErrorActionPreference = 'Stop'
$item = Get-Item -LiteralPath $File
if ($item.Name -cne 'spring-transaction-analyzer-windows-x64.exe' -or $item.PSIsContainer -or $item.LinkType) {
    throw 'Unexpected installer'
}
$signature = Get-AuthenticodeSignature -LiteralPath $item.FullName
if ($signature.Status -ne 'Valid') { throw "Signature rejected: $($signature.Status)" }
$signer = $signature.SignerCertificate.GetNameInfo(
    [System.Security.Cryptography.X509Certificates.X509NameType]::SimpleName, $false)
if ($signer -cne 'SignPath Foundation') { throw 'Unexpected publisher' }
if (!$signature.TimeStamperCertificate) { throw 'Missing Authenticode timestamp' }
$hash = (Get-FileHash -LiteralPath $item.FullName -Algorithm SHA256).Hash
"Verified publisher $signer. SHA-256 $hash" >> $env:GITHUB_STEP_SUMMARY
