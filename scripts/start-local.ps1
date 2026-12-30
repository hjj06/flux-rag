# Convenience script to start FluxRAG locally on Windows (zero Docker required).
$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $PSScriptRoot
$PyDir = Join-Path $Root "rag-engine-python"
$JavaDir = Join-Path $Root "rag-gateway-java"

Write-Host "Starting FluxRAG Python retrieval engine on http://localhost:8001 ..." -ForegroundColor Cyan
$pyProc = Start-Process -FilePath "python" -ArgumentList "app.py" -WorkingDirectory $PyDir -PassThru

try {
    $ready = $false
    for ($i = 0; $i -lt 25; $i++) {
        Start-Sleep -Milliseconds 400
        try {
            $h = Invoke-RestMethod -Uri "http://127.0.0.1:8001/health" -TimeoutSec 2
            if ($h.status -eq "UP") { $ready = $true; break }
        } catch {}
    }
    if (-not $ready) {
        throw "Python engine failed to become healthy on port 8001."
    }
    Write-Host "Python engine is UP." -ForegroundColor Green
    Write-Host "Starting FluxRAG Java gateway on http://localhost:8080 ..." -ForegroundColor Cyan
    Push-Location $JavaDir
    try {
        .\mvnw.cmd spring-boot:run
    } finally {
        Pop-Location
    }
} finally {
    if ($pyProc -and -not $pyProc.HasExited) {
        Write-Host "Stopping Python engine (PID $($pyProc.Id))..." -ForegroundColor Yellow
        Stop-Process -Id $pyProc.Id -Force
    }
}
