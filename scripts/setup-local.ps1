param([switch]$StartDatabase, [switch]$WindowsAuthentication)
. "$PSScriptRoot\common.ps1"
if ($StartDatabase -and $WindowsAuthentication) { throw 'Chọn Docker (-StartDatabase) hoặc SQL Server cài sẵn (-WindowsAuthentication).' }
Set-Location $ProjectRoot
if (!(Test-Path -LiteralPath '.env')) {
    $secure = Read-Host 'Đặt mật khẩu ban đầu cho admin (ít nhất 12 ký tự)' -AsSecureString
    $password = [Net.NetworkCredential]::new('', $secure).Password
    if ($password.Length -lt 12 -or [Text.Encoding]::UTF8.GetByteCount($password) -gt 72 -or $password.Contains("`n") -or $password.Contains("`r")) { throw 'Mật khẩu cần 12 ký tự trở lên, tối đa 72 byte UTF-8, không có xuống dòng.' }
    $random = New-Object byte[] 24
    $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
    $rng.GetBytes($random); $rng.Dispose()
    $sqlPassword = 'Sql!' + [Convert]::ToBase64String($random) + '9a'
    $url = Read-Host 'Firebase Realtime Database URL nếu cần nhập dữ liệu cũ (Enter để bỏ qua)' 
    if ($url -and $url -notmatch '^https://[a-zA-Z0-9.-]+(\.firebasedatabase\.app|\.firebaseio\.com)/?$') { throw 'Firebase Database URL không hợp lệ.' }
    @("SQL_PASSWORD=$sqlPassword", "ADMIN_PASSWORD=$password", "FIREBASE_DATABASE_URL=$($url.TrimEnd('/'))", 'GOOGLE_APPLICATION_CREDENTIALS=./secrets/firebase-service-account.json') | Set-Content -LiteralPath '.env' -Encoding utf8
    $password = $null; $sqlPassword = $null
    New-Item -ItemType Directory -Force -Path secrets | Out-Null
    Write-Host 'Đã tạo .env riêng. Chỉ cần khóa Firebase khi nhập lịch sử cũ hoặc dùng kho Firebase.'
} else { Write-Host 'Giữ nguyên .env hiện có.' }
Import-LocalEnvironment
if ($WindowsAuthentication) {
    $lines = @(Get-Content -LiteralPath '.env' -Encoding utf8 | Where-Object { $_ -notmatch '^(SPRING_PROFILES_ACTIVE|SQL_URL)=' })
    $lines += 'SPRING_PROFILES_ACTIVE=windows'
    $lines += 'SQL_URL=jdbc:sqlserver://localhost:1433;databaseName=TemperatureMonitor;integratedSecurity=true;encrypt=true;trustServerCertificate=true'
    $lines | Set-Content -LiteralPath '.env' -Encoding utf8
    Use-SqlWindowsAuth
    $init = @'
$ErrorActionPreference='Stop'
$ProgressPreference='SilentlyContinue'
Add-Type -AssemblyName System.Data
$c=New-Object System.Data.SqlClient.SqlConnection 'Server=localhost;Database=master;Integrated Security=True;Encrypt=True;TrustServerCertificate=True;Connect Timeout=5'
try {$c.Open();$cmd=$c.CreateCommand();$cmd.CommandText="IF DB_ID(N'TemperatureMonitor') IS NULL CREATE DATABASE TemperatureMonitor";$null=$cmd.ExecuteNonQuery();Write-Output 'Database TemperatureMonitor sẵn sàng.'} finally {$c.Dispose()}
'@
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($init))
    & powershell.exe -NoProfile -EncodedCommand $encoded
    if ($LASTEXITCODE -ne 0) { throw 'Tài khoản Windows cần quyền tạo/truy cập database. Xem docs/SETUP.md.' }
    Write-Host 'Dùng Windows Authentication. Bật TCP/IP cổng 1433 trong SQL Server Configuration Manager trước khi chạy API; script không tự đổi cấu hình dịch vụ.'
}
if ($StartDatabase) {
    & docker compose up -d sqlserver init
    if ($LASTEXITCODE -ne 0) { throw 'Chưa chạy được SQL Server. Kiểm tra Docker Desktop.' }
    Write-Host 'SQL Server đang khởi động. Kiểm tra: docker compose ps -a'
}
