. (Join-Path $PSScriptRoot 'mysql-env.ps1')
$settings = Get-Content -LiteralPath $settingsPath -Raw | ConvertFrom-StringData
if (-not $settings.RAGDIFF_REDIS_PASSWORD) { throw 'Run init-mysql.ps1 first.' }
$env:RAGDIFF_REDIS_PORT = if ($settings.RAGDIFF_REDIS_PORT) { $settings.RAGDIFF_REDIS_PORT } else { '16389' }
$env:RAGDIFF_REDIS_HOST = '127.0.0.1'
$env:RAGDIFF_REDIS_PASSWORD = $settings.RAGDIFF_REDIS_PASSWORD
Remove-Variable settings
