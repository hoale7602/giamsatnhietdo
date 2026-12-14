function Get-LocalMqttLan {
    $physical = @(Get-NetAdapter -Physical | Where-Object Status -eq 'Up' |
        Select-Object -ExpandProperty InterfaceIndex)
    $route = Get-NetRoute -AddressFamily IPv4 -DestinationPrefix '0.0.0.0/0' -ErrorAction SilentlyContinue |
        Where-Object {$_.State -eq 'Alive' -and $_.NextHop -ne '0.0.0.0' -and $_.InterfaceIndex -in $physical} |
        ForEach-Object {
            $interface = Get-NetIPInterface -InterfaceIndex $_.InterfaceIndex -AddressFamily IPv4
            if ($interface.ConnectionState -eq 'Connected') {
                [pscustomobject]@{ Index = $_.InterfaceIndex; Metric = $_.RouteMetric + $interface.InterfaceMetric }
            }
        } | Sort-Object Metric | Select-Object -First 1
    if (!$route) { return }

    Get-NetIPAddress -AddressFamily IPv4 -InterfaceIndex $route.Index |
        Where-Object {$_.AddressState -eq 'Preferred' -and !$_.SkipAsSource -and
            $_.IPAddress -notmatch '^(127\.|169\.254\.|0\.)'} |
        Select-Object -First 1
}

function Test-LocalMqttCertificate([string]$Address) {
    $certificate = Join-Path $ProjectRoot 'secrets/mqtt/server.crt'
    $openssl = (Get-Command openssl.exe -ErrorAction SilentlyContinue).Source
    if (!$openssl) { $openssl = 'C:/Program Files/Git/usr/bin/openssl.exe' }
    if (!(Test-Path -LiteralPath $certificate) -or !(Test-Path -LiteralPath $openssl)) { return $false }
    $check = & $openssl x509 -in $certificate -noout -checkip $Address 2>$null
    if ($LASTEXITCODE -ne 0 -or "$check" -notmatch 'does match certificate') { return $false }
    & $openssl x509 -in $certificate -noout -checkend 604800 2>$null | Out-Null
    return $LASTEXITCODE -eq 0
}

function Test-LocalMqttBroker([string]$Address) {
    if (!(Test-LocalMqttCertificate $Address)) { return $false }
    $java = Join-Path $env:JAVA_HOME 'bin/java.exe'
    if (!$env:MQTT_CA_FILE) { return $false }
    $ca = if ([IO.Path]::IsPathRooted($env:MQTT_CA_FILE)) { $env:MQTT_CA_FILE } else { Join-Path $ProjectRoot $env:MQTT_CA_FILE }
    $jar = Join-Path $ProjectRoot 'backend/target/temperature-monitor-1.0.0.jar'
    & $java '-Dloader.main=vn.iot.thermo.MqttReadiness' -cp $jar org.springframework.boot.loader.launch.PropertiesLauncher $ca $Address | Out-Host
    return $LASTEXITCODE -eq 0
}

function Test-LocalMqttListeners([string]$Address) {
    $docker = (Get-Command docker.exe -ErrorAction SilentlyContinue).Source
    if (!$docker) { $docker = 'C:/Program Files/Docker/Docker/resources/bin/docker.exe' }
    $container = if ($env:MQTT_BROKER_CONTAINER) { $env:MQTT_BROKER_CONTAINER } else { 'cambiennhietdo-mosquitto-1' }
    $running = & $docker inspect --format '{{.State.Running}}' $container 2>$null
    if ($LASTEXITCODE -ne 0 -or $running -ne 'true') { return $false }
    $listeners = @(Get-NetTCPConnection -State Listen -LocalPort 8883,8884 -ErrorAction SilentlyContinue)
    return [bool]($listeners | Where-Object {$_.LocalPort -eq 8883 -and $_.LocalAddress -in @($Address,'0.0.0.0')}) -and
        [bool]($listeners | Where-Object {$_.LocalPort -eq 8884 -and $_.LocalAddress -in @('127.0.0.1','0.0.0.0')})
}

function Get-LocalMqttRepairDecision($State, [string]$ObservedKey, [string]$ActiveKey,
                                     [long]$NowMs, [bool]$BrokerReady) {
    if (!$ObservedKey) {
        $State.Candidate = ''; $State.Since = $NowMs
        return 'WAIT'
    }
    if ($State.Candidate -ne $ObservedKey) {
        $State.Candidate = $ObservedKey; $State.Since = $NowMs
    }
    if ($ObservedKey -eq $ActiveKey -and $BrokerReady) { return 'READY' }
    if ($ObservedKey -eq $ActiveKey -and $State.FailedChecks -lt 3) { return 'WAIT' }
    if ($NowMs - $State.Since -lt 15000 -or $NowMs -lt $State.NextRepair) { return 'WAIT' }
    return 'REPAIR'
}

function Invoke-LocalMqttSetup([string]$Address) {
    & (Join-Path $PSScriptRoot 'setup-mqtt.ps1') -BrokerHost $Address | Out-Host
    if ($LASTEXITCODE -ne 0) { throw 'Chưa cập nhật được cấu hình broker MQTT cho LAN hiện tại.' }
}

function Initialize-LocalMqttNetwork {
    [CmdletBinding()]
    param()

    if ($env:MQTT_ENABLED -ne 'true' -or !$env:MQTT_BIND_ADDRESS -or
        $env:MQTT_AUTO_LAN -eq 'false') { return }

    $uri = [Uri]$env:MQTT_URI
    if ($uri.Scheme -ne 'ssl' -or $uri.Port -ne 8883 -or
        $uri.Host -ne $env:MQTT_BIND_ADDRESS -or
        $uri.HostNameType -ne [UriHostNameType]::IPv4 -or $uri.IsLoopback) { return }

    $lan = Get-LocalMqttLan
    if (!$lan) { throw 'Chưa tìm thấy IPv4 LAN để chạy MQTT.' }

    $profile = Get-NetConnectionProfile -InterfaceIndex $lan.InterfaceIndex -ErrorAction SilentlyContinue
    if ($profile.NetworkCategory -eq 'Public') {
        $trusted = $env:THERMOLINK_TRUSTED_NETWORK
        $principal = [Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent())
        if ($trusted -and $profile.Name -ceq $trusted -and
            $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
            Set-NetConnectionProfile -InterfaceIndex $lan.InterfaceIndex -NetworkCategory Private
            $profile = Get-NetConnectionProfile -InterfaceIndex $lan.InterfaceIndex
        } else {
            Write-Warning "Mạng '$($profile.Name)' dùng profile Public. Windows có thể chặn MQTT từ LAN."
        }
    }

    if ($lan.IPAddress -ne $uri.Host -or !(Test-LocalMqttCertificate $lan.IPAddress)) {
        Write-Host "Đang chuyển địa chỉ broker MQTT sang $($lan.IPAddress), giữ nguyên CA và tài khoản thiết bị."
        Invoke-LocalMqttSetup $lan.IPAddress
        Import-LocalEnvironment
    } elseif (!(Test-LocalMqttBroker $lan.IPAddress)) {
        $docker = (Get-Command docker.exe -ErrorAction SilentlyContinue).Source
        if (!$docker) { $docker = 'C:/Program Files/Docker/Docker/resources/bin/docker.exe' }
        $compose = Join-Path (Split-Path $docker) 'docker-compose.exe'
        if (Test-Path $compose) { & $compose -f compose.mqtt.yaml up -d --wait --wait-timeout 30 | Out-Host }
        else { & $docker compose -f compose.mqtt.yaml up -d --wait --wait-timeout 30 | Out-Host }
        if ($LASTEXITCODE -ne 0) { throw 'Docker chưa khởi động được broker MQTT.' }
    }
    $verifyLan = Get-LocalMqttLan
    if (!$verifyLan -or $verifyLan.IPAddress -ne $lan.IPAddress -or
        $verifyLan.InterfaceIndex -ne $lan.InterfaceIndex -or !(Test-LocalMqttBroker $lan.IPAddress)) {
        throw 'LAN thay đổi hoặc broker/chứng chỉ chưa sẵn sàng; sẽ thử lại sau khi mạng ổn định.'
    }
    $lan | Add-Member -NotePropertyName NetworkProfile -NotePropertyValue "$($profile.Name)|$($profile.NetworkCategory)" -Force
    return $lan
}

function Open-LocalMqttBeacon($Lan) {
    $ip = [Net.IPAddress]::Parse($Lan.IPAddress)
    $broadcastBytes = $ip.GetAddressBytes()
    for ($bit = $Lan.PrefixLength; $bit -lt 32; ++$bit) {
        $octet = [int][Math]::Floor($bit / 8)
        $broadcastBytes[$octet] = $broadcastBytes[$octet] -bor (128 -shr ($bit % 8))
    }
    $broadcast = [Net.IPAddress]::new($broadcastBytes)
    $client = [Net.Sockets.UdpClient]::new([Net.IPEndPoint]::new($ip, 0))
    $client.EnableBroadcast = $true
    @{Client = $client; Target = [Net.IPEndPoint]::new($broadcast, 41883)}
}

function Start-LocalMqttBeacon($Lan) {
    Start-Job -ArgumentList $PSScriptRoot,$Lan.IPAddress,$Lan.PrefixLength,$Lan.InterfaceIndex,$Lan.NetworkProfile -ScriptBlock {
        param($Scripts,$Address,$PrefixLength,$InterfaceIndex,$NetworkProfile)
        . (Join-Path $Scripts 'common.ps1')
        . (Join-Path $Scripts 'mqtt-local-network.ps1')
        Set-Location $ProjectRoot
        $current = @{IPAddress = $Address; PrefixLength = $PrefixLength; InterfaceIndex = $InterfaceIndex; NetworkProfile = $NetworkProfile}
        $beacon = $null
        $connected = $true
        $brokerReady = $true
        $timer = [Diagnostics.Stopwatch]::StartNew()
        $repair = @{Candidate='';Since=0L;NextRepair=0L;FailedChecks=0}
        $nextHealth = 0L
        $nextCheck = [DateTime]::UtcNow.AddSeconds(8)
        $payload = [Text.Encoding]::ASCII.GetBytes('THERMOLINK-MQTT-1')
        $stateFile = Join-Path $ProjectRoot '.build/mqtt-lan-status.log'
        New-Item -ItemType Directory -Force (Split-Path $stateFile) | Out-Null
        Set-Content -LiteralPath $stateFile -Value "$(Get-Date -Format o) Broker LAN $Address`:8883 verified; watcher started"
        $lastStatus = 'READY'
        try {
            while ($true) {
                try {
                    if ([DateTime]::UtcNow -ge $nextCheck) {
                        $nextCheck = [DateTime]::UtcNow.AddSeconds(8)
                        $lan = Get-LocalMqttLan
                        $connected = $false
                        $observedKey = if ($lan) { $lan.IPAddress } else { '' }
                        $activeKey = $current.IPAddress
                        if ($observedKey -ne $activeKey) { $brokerReady = $false }
                        if ($lan -and $timer.ElapsedMilliseconds -ge $nextHealth) {
                            $brokerReady = Test-LocalMqttListeners $lan.IPAddress
                            if ($brokerReady) { $repair.FailedChecks = 0 } else { $repair.FailedChecks++ }
                            $nextHealth = $timer.ElapsedMilliseconds + 8000
                        }
                        $decision = Get-LocalMqttRepairDecision $repair $observedKey $activeKey $timer.ElapsedMilliseconds $brokerReady
                        if ($decision -ne 'READY') {
                            if ($beacon) { $beacon.Client.Dispose(); $beacon = $null }
                            if ($decision -eq 'WAIT') {
                                if ($lastStatus -ne 'WAIT') {
                                    Add-Content -LiteralPath $stateFile -Value "$(Get-Date -Format o) MQTT LAN watcher waiting; listenerFailures=$($repair.FailedChecks); beacon paused"
                                    $lastStatus = 'WAIT'
                                }
                                Start-Sleep -Seconds 4; continue
                            }
                            $repair.NextRepair = $timer.ElapsedMilliseconds + 30000
                            Import-LocalEnvironment
                            $updated = Initialize-LocalMqttNetwork -WarningVariable rebindWarning 3>$null 6>$null
                            if (!$updated) { throw 'MQTT LAN repair chưa trả về cấu hình; giữ beacon tắt và thử lại.' }
                            $current = $updated
                            $brokerReady = $true
                            $repair.FailedChecks = 0
                            $nextHealth = $timer.ElapsedMilliseconds + 8000
                            Add-Content -LiteralPath $stateFile -Value "$(Get-Date -Format o) Broker LAN $($current.IPAddress):8883 $rebindWarning"
                            $lastStatus = 'READY'
                        }
                        if ($lan -and $current.PrefixLength -ne $lan.PrefixLength) {
                            if ($beacon) { $beacon.Client.Dispose(); $beacon = $null }
                            $current.PrefixLength = $lan.PrefixLength
                        }
                        $connected = $true
                    }
                    if ($connected) {
                        if ($lastStatus -ne 'READY') {
                            Add-Content -LiteralPath $stateFile -Value "$(Get-Date -Format o) Broker LAN $($current.IPAddress):8883 verified; recovered"
                            $lastStatus = 'READY'
                        }
                        if (!$beacon) { $beacon = Open-LocalMqttBeacon $current }
                        [void]$beacon.Client.Send($payload, $payload.Length, $beacon.Target)
                    }
                } catch {
                    $lastStatus = 'ERROR'
                    $connected = $false; $brokerReady = $false
                    $repair.NextRepair = $timer.ElapsedMilliseconds + 30000
                    if ($beacon) { $beacon.Client.Dispose(); $beacon = $null }
                    Add-Content -LiteralPath $stateFile -Value "$(Get-Date -Format o) MQTT LAN watcher: $($_.Exception.Message)"
                }
                Start-Sleep -Seconds 4
            }
        } finally {
            if ($beacon) { $beacon.Client.Dispose() }
        }
    }
}
