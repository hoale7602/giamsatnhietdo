param(
    [string]$BrokerHost = 'localhost',
    [string]$DeviceId,
    [switch]$Revoke
)
. "$PSScriptRoot\common.ps1"
Set-Location $ProjectRoot
if ($BrokerHost -notmatch '^[A-Za-z0-9.-]{1,111}$') { throw 'BrokerHost không hợp lệ.' }
$bindIp = [Net.Dns]::GetHostAddresses($BrokerHost) | Where-Object {
    $_.AddressFamily -eq [Net.Sockets.AddressFamily]::InterNetwork
} | Select-Object -First 1
if (!$bindIp) { throw 'BrokerHost needs an IPv4 address on the Docker host.' }
if ($DeviceId -and $DeviceId -cnotmatch '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$') { throw 'DeviceId không hợp lệ.' }
if ($Revoke -and !$DeviceId) { throw 'Cần DeviceId khi thu hồi.' }
$docker = (Get-Command docker.exe -ErrorAction SilentlyContinue).Source
if (!$docker) { $docker = 'C:/Program Files/Docker/Docker/resources/bin/docker.exe' }
$openssl = (Get-Command openssl.exe -ErrorAction SilentlyContinue).Source
if (!$openssl) { $openssl = 'C:/Program Files/Git/usr/bin/openssl.exe' }
if (!(Test-Path -LiteralPath $openssl)) { throw 'Cần OpenSSL (ví dụ từ Git for Windows).' }
$env:Path = (Split-Path $docker) + [IO.Path]::PathSeparator + $env:Path
if (!(Test-Path -LiteralPath $docker)) { throw 'Cần Docker Desktop hoặc Docker CLI đã kết nối engine.' }
& $docker info --format '{{.ServerVersion}}'
if ($LASTEXITCODE -ne 0) { throw 'Docker engine chưa hoạt động.' }

$credentials = Join-Path $ProjectRoot 'secrets/mqtt'
$authority = Join-Path $ProjectRoot 'secrets/mqtt-ca'
New-Item -ItemType Directory -Force $credentials,$authority | Out-Null
function Invoke-OpenSsl {
    & $openssl @args
    if ($LASTEXITCODE -ne 0) { throw 'OpenSSL không hoàn thành thao tác.' }
}
$caKey = Join-Path $authority 'ca.key'
$caCert = Join-Path $credentials 'ca.crt'
$serverKey = Join-Path $credentials 'server.key'
$serverCert = Join-Path $credentials 'server.crt'
if (!(Test-Path $caKey) -and !(Test-Path $caCert)) {
    Invoke-OpenSsl req -x509 -newkey rsa:3072 -sha256 -nodes -keyout $caKey -out $caCert -days 3650 -subj '/CN=ThermoLink MQTT CA' -addext 'basicConstraints=critical,CA:TRUE'
}
if (!(Test-Path $caKey) -or !(Test-Path $caCert)) { throw 'CA chưa đầy đủ. Khôi phục khóa và chứng chỉ CA trước khi tiếp tục.' }
$matchesHost = $false
if (Test-Path $serverCert) {
    if ($BrokerHost -match '^(\d{1,3}\.){3}\d{1,3}$') { $check = & $openssl x509 -in $serverCert -noout -checkip $BrokerHost }
    else { $check = & $openssl x509 -in $serverCert -noout -checkhost $BrokerHost }
    $matchesHost = "$check" -match 'does match'
    if ($matchesHost) {
        & $openssl x509 -in $serverCert -noout -checkend 604800 | Out-Null
        $matchesHost = $LASTEXITCODE -eq 0
    }
}
if (!$matchesHost) {
    $serverRequest = Join-Path $authority 'server.csr'
    $extensions = Join-Path $authority 'server-extensions.cnf'
    $san = if ($BrokerHost -match '^(\d{1,3}\.){3}\d{1,3}$') { "IP:$BrokerHost" } else { "DNS:$BrokerHost" }
    @("subjectAltName = DNS:localhost,IP:127.0.0.1,$san", 'extendedKeyUsage = serverAuth') | Set-Content -LiteralPath $extensions -Encoding ascii
    Invoke-OpenSsl req -new -newkey rsa:2048 -nodes -keyout $serverKey -out $serverRequest -subj "/CN=$BrokerHost"
    Invoke-OpenSsl x509 -req -in $serverRequest -CA $caCert -CAkey $caKey -CAcreateserial -out $serverCert -days 365 -sha256 -extfile $extensions
}
$certificate = (Get-Content -Raw $caCert).Trim()
@"
#pragma once
static constexpr char MQTT_CA_PEM[] = R"PEM(
$certificate
)PEM";
"@ | Set-Content -LiteralPath (Join-Path $ProjectRoot 'ESP32_OLED_Test/MqttCa.local.h') -Encoding ascii

function Update-BrokerPassword($name, $password, [switch]$Remove) {
    $arguments = @()
    if ($Remove) { $arguments += '-D' }
    else {
        $arguments += '-b'
        if (!(Test-Path (Join-Path $credentials 'passwords'))) { $arguments += '-c' }
    }
    $arguments += @('/credentials/passwords', $name)
    if (!$Remove) { $arguments += $password }
    & $docker run --rm --user 0:0 --volume "${credentials}:/credentials" --entrypoint mosquitto_passwd eclipse-mosquitto:2 @arguments
    if ($LASTEXITCODE -ne 0) { throw 'Không cập nhật được mật khẩu MQTT.' }
}

function New-BrokerPassword {
    $bytes = New-Object byte[] 24
    $generator = [Security.Cryptography.RandomNumberGenerator]::Create()
    try { $generator.GetBytes($bytes) }
    finally { $generator.Dispose() }
    [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
}

$passwordLock = [IO.File]::Open((Join-Path $credentials '.passwords.lock'), [IO.FileMode]::OpenOrCreate,
    [IO.FileAccess]::Write, [IO.FileShare]::ReadWrite)
try {
    $passwordLock.Lock(0, [long]::MaxValue)
    Import-LocalEnvironment
    $previousBindAddress = $env:MQTT_BIND_ADDRESS
    if (!$env:MQTT_PASSWORD -or !(Test-Path (Join-Path $credentials 'passwords'))) {
        $generated = New-BrokerPassword
        Update-BrokerPassword 'thermolink-backend' $generated
        $env:MQTT_PASSWORD = $generated
    }
    $env:MQTT_BIND_ADDRESS = $bindIp.IPAddressToString
    $lines = @(Get-Content -LiteralPath '.env' -Encoding utf8 |
        Where-Object { $_ -notmatch '^(MQTT_PASSWORD|MQTT_USERNAME|MQTT_URI|MQTT_CA_FILE|MQTT_ENABLED|MQTT_BIND_ADDRESS)=' })
    $lines += @("MQTT_PASSWORD=$env:MQTT_PASSWORD", 'MQTT_USERNAME=thermolink-backend', "MQTT_URI=ssl://${BrokerHost}:8883",
        'MQTT_CA_FILE=./secrets/mqtt/ca.crt', 'MQTT_ENABLED=true', "MQTT_BIND_ADDRESS=$env:MQTT_BIND_ADDRESS")
    if ($DeviceId) {
        if ($Revoke) { Update-BrokerPassword $DeviceId '' -Remove }
        else {
            $devicePassword = New-BrokerPassword
            Update-BrokerPassword $DeviceId $devicePassword
            $passwordFile = Join-Path $authority "$DeviceId.password"
            Set-Content -LiteralPath $passwordFile -Value $devicePassword -Encoding ascii
            Write-Host "Đã lưu mật khẩu thiết bị vào $passwordFile"
        }
    }
    $permissionCommand = 'cp /source/passwords /source/server.crt /source/server.key /source/ca.crt /credentials/ && chown 1883:1883 /credentials/* && chmod 640 /credentials/passwords /credentials/server.key && chmod 644 /credentials/server.crt /credentials/ca.crt'
    & $docker run --rm --user 0:0 --volume "${credentials}:/source:ro" --volume "thermolink-mqtt-credentials:/credentials" --entrypoint sh eclipse-mosquitto:2 -c $permissionCommand
    if ($LASTEXITCODE -ne 0) { throw 'Cannot prepare the broker credential volume.' }
    $compose = Join-Path (Split-Path $docker) 'docker-compose.exe'
    function Invoke-BrokerCompose {
        if (Test-Path -LiteralPath $compose) { & $compose -f compose.mqtt.yaml @args }
        else { & $docker compose -f compose.mqtt.yaml @args }
        if ($LASTEXITCODE -ne 0) { throw 'Docker Compose không hoàn thành thao tác với broker.' }
    }
    Invoke-BrokerCompose up -d --wait --wait-timeout 30
    if ($DeviceId -or (!$matchesHost -and $previousBindAddress -eq $env:MQTT_BIND_ADDRESS)) {
        Invoke-BrokerCompose kill --signal SIGHUP mosquitto
    }
    $lines | Set-Content -LiteralPath '.env' -Encoding utf8
    Invoke-BrokerCompose ps
} finally {
    $passwordLock.Dispose()
}
