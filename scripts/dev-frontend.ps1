. "$PSScriptRoot\common.ps1"
Push-Location (Join-Path $ProjectRoot 'frontend')
try { Invoke-ProjectNpm start } finally { Pop-Location }
