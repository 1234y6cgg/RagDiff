param([ValidateRange(1,65535)][int]$Port = 8080)
$ErrorActionPreference = 'Stop'
& (Join-Path $PSScriptRoot 'init-mysql.ps1')
. (Join-Path $PSScriptRoot 'mysql-env.ps1')
$jar = Join-Path $PSScriptRoot 'target/ragdiff.jar'
if (-not (Test-Path -LiteralPath $jar)) { throw 'Build with .\mvnw.cmd clean verify first.' }
Write-Host "After startup open http://127.0.0.1:$Port/history.html"
& java -jar $jar "--server.port=$Port"
