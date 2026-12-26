# Launch RagDiff on another local port without persisting service keys.
param(
    [ValidateRange(1,65535)][int]$Port = 8082,
    [switch]$WithJudge
)
$ErrorActionPreference = 'Stop'
$jar = Join-Path $PSScriptRoot 'target/ragdiff.jar'
if (-not (Test-Path -LiteralPath $jar)) { throw 'Build with .\mvnw.cmd clean verify first.' }

function Read-RagDiffSecret {
    param([string]$Label)
    $secure = Read-Host "$Label API key (Enter for no authentication)" -AsSecureString
    try { return [System.Net.NetworkCredential]::new('', $secure).Password }
    finally { $secure.Dispose() }
}

$settings = @{}
foreach ($side in @('BASELINE','CANDIDATE')) {
    $prefix = "RAGDIFF_$side"
    $url = (Read-Host "$side full POST URL").Trim()
    if (-not $url) { throw "Missing $side URL" }
    $settings[$prefix + '_URL'] = $url
    $settings[$prefix + '_API_KEY'] = Read-RagDiffSecret $side
}
if ($WithJudge) {
    $settings['RAGDIFF_JUDGE_URL'] = (Read-Host 'Full Chat Completions URL').Trim()
    $settings['RAGDIFF_JUDGE_MODEL'] = (Read-Host 'Model ID').Trim()
    $settings['RAGDIFF_JUDGE_API_KEY'] = Read-RagDiffSecret 'Judge'
}
$previous = @{}
try {
    foreach ($key in $settings.Keys) {
        $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
        [Environment]::SetEnvironmentVariable($key, $settings[$key], 'Process')
    }
    Write-Host "After startup open http://127.0.0.1:$Port/batch.html"
    & java -jar $jar "--server.port=$Port"
} finally {
    foreach ($key in $previous.Keys) {
        [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process')
    }
    $settings.Clear()
    $previous.Clear()
}
