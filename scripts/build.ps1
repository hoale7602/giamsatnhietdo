. "$PSScriptRoot\common.ps1"
Use-Java21
Push-Location (Join-Path $ProjectRoot 'frontend')
try {
    Invoke-ProjectNpm ci --no-audit --no-fund
    Invoke-ProjectNpm run build
    Invoke-ProjectNpm test
} finally { Pop-Location }
Push-Location (Join-Path $ProjectRoot 'backend')
try {
    & .\mvnw.cmd verify
    if ($LASTEXITCODE -ne 0) { throw 'Build hoặc kiểm thử API không thành công.' }
} finally { Pop-Location }
Write-Host 'Build hoàn tất: backend/target/temperature-monitor-1.0.0.jar'
