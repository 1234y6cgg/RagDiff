param([switch]$UseJar)
$ErrorActionPreference='Stop'
Push-Location $PSScriptRoot
try {
    if (-not $UseJar) {
        & .\mvnw.cmd -B -ntp -DskipTests package
        if ($LASTEXITCODE -ne 0) { throw 'Maven package failed' }
    }
    if (-not (Test-Path -LiteralPath 'target/ragdiff.jar')) { throw 'Missing target/ragdiff.jar' }
    $file=Join-Path $PSScriptRoot '.env.release'
    if (-not (Test-Path -LiteralPath $file)) {
        $rng=[Security.Cryptography.RandomNumberGenerator]::Create()
        try {
            $lines=foreach ($key in 'MYSQL_ROOT_PASSWORD','RAGDIFF_DB_PASSWORD','RAGDIFF_REDIS_PASSWORD','RAGDIFF_ADMIN_PASSWORD','RAGDIFF_JWT_SECRET') {
                $bytes=New-Object byte[] 32
                $rng.GetBytes($bytes)
                $key+'='+[Convert]::ToBase64String($bytes)
            }
            $stream=[IO.File]::Open($file,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write)
            try {
                $buffer=[Text.Encoding]::ASCII.GetBytes(($lines -join [Environment]::NewLine)+[Environment]::NewLine)
                $stream.Write($buffer,0,$buffer.Length)
            } finally { $stream.Dispose() }
        } finally { $rng.Dispose() }
    }
    docker compose --env-file .env.release -f compose.release.yaml up -d --build --wait --wait-timeout 240
    if ($LASTEXITCODE -ne 0) { throw 'Check Docker Compose service health' }
    Write-Output 'RagDiff team ready. Default URL http://127.0.0.1:18090/account.html'
    Write-Output 'Initial admin password is RAGDIFF_ADMIN_PASSWORD in .env.release. Change it after login.'
} finally { Pop-Location }
