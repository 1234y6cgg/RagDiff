# Start a private RagDiff session. Credentials are passed to Java via process
# environment only. No settings are stored in the repository or user profile.
param([ValidateRange(1,65535)][int]$Port = 8081)
$ErrorActionPreference = 'Stop'
$jar = Join-Path $PSScriptRoot 'target/ragdiff.jar'
if (-not (Test-Path -LiteralPath $jar)) {
    Write-Host 'Build the project first with .\mvnw.cmd clean verify'
    exit 1
}
$endpoint = (Read-Host 'Full Chat Completions URL').Trim()
$model = (Read-Host 'Model ID').Trim()
if (-not $endpoint -or -not $model) { throw 'Both URL and model are required.' }
$secret = Read-Host 'API key (leave blank for a local service without authentication)' -AsSecureString
$oldUrl = $env:RAGDIFF_JUDGE_URL
$oldModel = $env:RAGDIFF_JUDGE_MODEL
$oldKey = $env:RAGDIFF_JUDGE_API_KEY
try {
    $env:RAGDIFF_JUDGE_URL = $endpoint
    $env:RAGDIFF_JUDGE_MODEL = $model
    $env:RAGDIFF_JUDGE_API_KEY = [System.Net.NetworkCredential]::new('', $secret).Password
    Write-Host "After startup, open http://127.0.0.1:$Port/#judge and click Run Judge."
    & java -jar $jar "--server.port=$Port"
} finally {
    $env:RAGDIFF_JUDGE_URL = $oldUrl
    $env:RAGDIFF_JUDGE_MODEL = $oldModel
    $env:RAGDIFF_JUDGE_API_KEY = $oldKey
    $secret.Dispose()
}
