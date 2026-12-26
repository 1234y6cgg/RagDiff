# Generate per-installation credentials once. Retain .env together with the local volume.
$ErrorActionPreference = 'Stop'
$path = Join-Path $PSScriptRoot '.env'
function New-RagDiffPassword {
    $bytes = New-Object byte[] 32
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $random.GetBytes($bytes) } finally { $random.Dispose() }
    return [BitConverter]::ToString($bytes).Replace('-', '')
}
if (-not (Test-Path -LiteralPath $path)) {
    @("MYSQL_ROOT_PASSWORD=$(New-RagDiffPassword)", "RAGDIFF_DB_PASSWORD=$(New-RagDiffPassword)",
      'RAGDIFF_DB_PORT=13316') | Out-File -FilePath $path -Encoding ascii -NoClobber
}
if (-not (Select-String -LiteralPath $path -Pattern '^RAGDIFF_REDIS_PASSWORD=' -Quiet)) {
    Add-Content -LiteralPath $path -Value ("`nRAGDIFF_REDIS_PASSWORD=" + (New-RagDiffPassword)) -Encoding ascii
}
Push-Location $PSScriptRoot
try {
    docker compose up -d --wait --wait-timeout 120 mysql
    if ($LASTEXITCODE -ne 0) { throw 'Unable to start RagDiff MySQL.' }
} finally { Pop-Location }
