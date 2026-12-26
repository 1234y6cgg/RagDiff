param([ValidateRange(1,65535)][int]$Port = 8080)
$ErrorActionPreference = 'Stop'
$jar = Join-Path $PSScriptRoot 'target/ragdiff.jar'
if (-not (Test-Path -LiteralPath $jar)) { throw 'Build with .\mvnw.cmd clean verify first.' }
& (Join-Path $PSScriptRoot 'init-mysql.ps1')
Push-Location $PSScriptRoot
try {
    docker compose --profile queue up -d --wait --wait-timeout 120 redis
    if ($LASTEXITCODE -ne 0) { throw 'Unable to start RagDiff Redis.' }
} finally { Pop-Location }
. (Join-Path $PSScriptRoot 'queue-env.ps1')
Write-Host "After startup open http://127.0.0.1:$Port/batch.html"
& java -jar $jar "--server.port=$Port"
