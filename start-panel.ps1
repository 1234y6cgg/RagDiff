# Use a trusted configuration file. Keep credentials out of JSON.
param(
    [string]$ConfigFile = (Join-Path $PSScriptRoot 'data/judges.json'),
    [ValidateRange(1,65535)][int]$Port = 8081,
    [switch]$WithRag
)
$ErrorActionPreference = 'Stop'
$jar = Join-Path $PSScriptRoot 'target/ragdiff.jar'
if (-not (Test-Path -LiteralPath $jar)) { throw 'Build with .\mvnw.cmd clean verify first.' }
if (-not (Test-Path -LiteralPath $ConfigFile)) { throw 'Copy examples/judges.json to data/judges.json and edit it first.' }
$json = Get-Content -LiteralPath $ConfigFile -Raw -Encoding utf8
$models = @($json | ConvertFrom-Json)
if ($models.Count -lt 1 -or $models.Count -gt 4) { throw 'Choose 1 to 4 judges.' }
$previous = $env:RAGDIFF_JUDGES
$temporary = @()
try {
    foreach ($entry in $models) {
        if ($entry.url -match '\.example\.com/') { throw 'Replace the example URLs, models and unit prices first.' }
        Write-Host "$($entry.model) at $($entry.url)"
        $name = $entry.apiKeyEnv
        if (-not $name) { continue }
        if ($name -cnotmatch '^RAGDIFF_[A-Z0-9_]+_API_KEY$') { throw 'Invalid apiKeyEnv.' }
        if ([Environment]::GetEnvironmentVariable($name,'Process')) { continue }
        $secret = Read-Host "$name" -AsSecureString
        try {
            [Environment]::SetEnvironmentVariable($name,[System.Net.NetworkCredential]::new('', $secret).Password,'Process')
            $temporary += $name
        } finally { $secret.Dispose() }
    }
    $env:RAGDIFF_JUDGES = $json
    if ($WithRag) {
        & (Join-Path $PSScriptRoot 'start-batch.ps1') -Port $Port
    } else {
        Write-Host "Open http://127.0.0.1:$Port/#judge and click Run Judge."
        & java -jar $jar "--server.port=$Port"
    }
} finally {
    $env:RAGDIFF_JUDGES = $previous
    foreach ($name in $temporary) { [Environment]::SetEnvironmentVariable($name,$null,'Process') }
}
