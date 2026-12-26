# Dot-source in PowerShell before running a CLI command against the Compose database.
$settingsPath = Join-Path $PSScriptRoot '.env'
if (-not (Test-Path -LiteralPath $settingsPath)) { throw 'Run .\init-mysql.ps1 first.' }
$settings = Get-Content -LiteralPath $settingsPath -Raw | ConvertFrom-StringData
if (-not $settings.RAGDIFF_DB_PASSWORD -or $settings.RAGDIFF_DB_PORT -notmatch '^\d+$') {
    throw 'Invalid RagDiff database settings.'
}
$env:RAGDIFF_DB_URL = "jdbc:mysql://127.0.0.1:$($settings.RAGDIFF_DB_PORT)/ragdiff?sslMode=DISABLED&allowPublicKeyRetrieval=true&connectionTimeZone=UTC"
$env:RAGDIFF_DB_USER = 'ragdiff'
$env:RAGDIFF_DB_PASSWORD = $settings.RAGDIFF_DB_PASSWORD
Remove-Variable settings
