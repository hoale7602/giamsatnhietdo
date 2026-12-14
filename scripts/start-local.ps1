param([switch]$ImportFirebase, [switch]$Diagnostics, [string]$Artifact)
. "$PSScriptRoot\common.ps1"
Set-Location $ProjectRoot
Import-LocalEnvironment
if ($Diagnostics) {
    $env:INGEST_LOG_LEVEL = 'DEBUG'
    $env:MQTT_LOG_LEVEL = 'DEBUG'
}
Use-Java21
if ($env:SPRING_PROFILES_ACTIVE -eq 'windows') { Use-SqlWindowsAuth }
$jar = if ($Artifact) { (Resolve-Path -LiteralPath $Artifact).Path } else { Join-Path $ProjectRoot 'backend\target\temperature-monitor-1.0.0.jar' }
if (!(Test-Path -LiteralPath $jar)) { throw 'Chạy .\scripts\build.ps1 trước.' }
if ($env:TELEMETRY_STORE -eq 'firebase' -and (!$env:GOOGLE_APPLICATION_CREDENTIALS -or !(Test-Path -LiteralPath $env:GOOGLE_APPLICATION_CREDENTIALS))) { throw 'Thiếu khóa Firebase tại đường dẫn GOOGLE_APPLICATION_CREDENTIALS. Xem docs/SETUP.md.' }
$lan = $null
if (!$ImportFirebase) {
    . "$PSScriptRoot\mqtt-local-network.ps1"
    $lan = Initialize-LocalMqttNetwork
    if ((Test-Path -LiteralPath (Join-Path $ProjectRoot 'secrets/mqtt/server.crt')) -and
        (Test-Path -LiteralPath (Join-Path $ProjectRoot 'secrets/mqtt/server.key'))) {
        if (!$env:APP_INGEST_HTTPSPORT) { $env:APP_INGEST_HTTPSPORT = '8443' }
        Write-Host "HTTPS ingest cho ESP trên cổng $env:APP_INGEST_HTTPSPORT"
    }
}
if ($env:MQTT_CA_FILE -and ![IO.Path]::IsPathRooted($env:MQTT_CA_FILE)) {
    $env:MQTT_CA_FILE = Join-Path $ProjectRoot $env:MQTT_CA_FILE
}
if ($ImportFirebase) {
    if (!$env:GOOGLE_APPLICATION_CREDENTIALS -or !(Test-Path -LiteralPath $env:GOOGLE_APPLICATION_CREDENTIALS)) {
        throw 'Firebase import requires GOOGLE_APPLICATION_CREDENTIALS.'
    }
    & (Join-Path $env:JAVA_HOME 'bin\java.exe') -jar $jar --server.address=127.0.0.1 --server.port=0 --app.telemetry-store=sql --app.mqtt.enabled=false --app.telegram.workers-enabled=false --app.import-firebase=true
    exit $LASTEXITCODE
}
Write-Host 'Khởi động ThermoLink: http://localhost:8080 (dùng IP máy này khi mở từ điện thoại).'
$beacon = $null
try {
    if ($lan) {
        $beacon = Start-LocalMqttBeacon $lan
        $env:MQTT_URI = 'ssl://127.0.0.1:8884'
    }
    & (Join-Path $env:JAVA_HOME 'bin\java.exe') -jar $jar
} finally {
    if ($beacon) { Remove-Job -Job $beacon -Force }
}
