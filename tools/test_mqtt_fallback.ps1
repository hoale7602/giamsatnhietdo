param(
    [Parameter(Mandatory=$true)][string]$SerialDirectory,
    [Parameter(Mandatory=$true)][string]$Output,
    [ValidateRange(1,20)][int]$Cycles=3,
    [ValidateRange(20,60)][int]$PauseSeconds=30
)
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $root
$directory=[IO.Path]::GetFullPath($Output)
if(!$directory.StartsWith($root+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){throw 'Output must be inside project'}
New-Item -ItemType Directory -Force $directory|Out-Null
if(Test-Path (Join-Path $directory 'status.json')){throw 'Choose a new test directory'}
$docker='C:\Program Files\Docker\Docker\resources\bin\docker.exe'
$container='cambiennhietdo-mosquitto-1'
$serialLog=Join-Path $SerialDirectory 'serial.log'
$serialStatus=Join-Path $SerialDirectory 'status.json'
$state=[ordered]@{state='RUNNING';pid=$PID;startedAt=[DateTimeOffset]::Now.ToString('o');planned=$Cycles;completed=0;pauseSeconds=$PauseSeconds;scope='Paused broker; API and Wi-Fi stay running; application ACK required'}
$results=@();$paused=$false;$containerId=$null
function Save-State {
    $state.updatedAt=[DateTimeOffset]::Now.ToString('o')
    $state|ConvertTo-Json -Depth 6|Set-Content (Join-Path $directory 'status.json') -Encoding utf8
}
function Check-Collector {
    if(Test-Path (Join-Path $directory 'STOP')){throw 'Stopped by STOP marker'}
    $collector=Get-Content $serialStatus -Raw|ConvertFrom-Json
    if($collector.state -ne 'RECORDING' -or ([DateTimeOffset]::Now-[DateTimeOffset]$collector.updatedAt).TotalSeconds -gt 10){throw 'Serial recording is not current'}
}
function Read-Acks([DateTimeOffset]$After) {
    $replay=$false
    foreach($line in Get-Content -LiteralPath $serialLog){
        if($line -match '\[serial\] LOG_BEGIN'){$replay=$true;continue}
        if($line -match '^(\S+) \[serial\] (LOG_END|rst:|ESP-ROM:|ets )'){
            $at=[DateTimeOffset]$Matches[1];$kind=$Matches[2];$replay=$false
            if($kind -ne 'LOG_END' -and $at -ge [DateTimeOffset]$state.startedAt){throw 'Unexpected MCU reset during broker pause'}
            continue
        }
        if($replay){continue}
        if($line -match '^(\S+) \[serial\] .*Wi-Fi action=' -and [DateTimeOffset]$Matches[1] -ge [DateTimeOffset]$state.startedAt){throw 'Wi-Fi recovery intervened during a broker-only fault'}
        if($line -match '^(\S+) \[serial\] .*\[DELIVERY\] id=([a-f0-9]{32}-\d+) code=200 via=(MQTT|HTTP) ageMs=(\d+)'){
            $at=[DateTimeOffset]$Matches[1]
            if($at -ge $After -and [int]$Matches[4] -lt 10000){[pscustomobject]@{at=$at;sampleId=$Matches[2];via=$Matches[3];ageMs=[int]$Matches[4]}}
        }
    }
}
try {
    Check-Collector
    $containerId=& $docker inspect --format '{{.Id}}' $container
    if($LASTEXITCODE -ne 0 -or $containerId -notmatch '^[a-f0-9]{64}$'){throw 'Expected production broker container'}
    $state.containerId=$containerId;Save-State
    for($cycle=1;$cycle -le $Cycles;$cycle++){
        $deadline=[DateTimeOffset]::Now.AddSeconds(75);$baseline=$null
        do {
            Check-Collector
            $baseline=Read-Acks ([DateTimeOffset]::Now.AddSeconds(-10))|Where-Object via -eq 'MQTT'|Select-Object -Last 1
            if($baseline){break};Start-Sleep -Milliseconds 250
        }while([DateTimeOffset]::Now -lt $deadline)
        if(!$baseline){throw 'No fresh MQTT baseline'}
        $start=[DateTimeOffset]::Now
        $event=[ordered]@{cycle=$cycle;intentional=$true;pausedAt=$start.ToString('o');baselineAckAt=$baseline.at.ToString('o')}
        $state.phase='PAUSING';$state.currentCycle=$cycle;Save-State
        & $docker pause $containerId|Out-Null
        if($LASTEXITCODE -ne 0){throw 'Broker pause failed'}
        $paused=$true;$end=$start.AddSeconds($PauseSeconds);$http=$null;$checks=0
        while([DateTimeOffset]::Now -lt $end){
            Check-Collector
            if([int](Invoke-WebRequest 'http://127.0.0.1:8080/' -UseBasicParsing -TimeoutSec 3).StatusCode -ne 200){throw 'API unavailable during broker-only pause'}
            $checks++
            if(!$http){$http=Read-Acks $start|Where-Object via -eq 'HTTP'|Select-Object -First 1}
            $state.phase='PAUSED';Save-State;Start-Sleep -Seconds 1
        }
        $event.unpausedAt=[DateTimeOffset]::Now.ToString('o')
        & $docker unpause $containerId|Out-Null
        if($LASTEXITCODE -ne 0){throw 'Broker resume failed'}
        $paused=$false
        if($http){
            $event.firstHttpAt=$http.at.ToString('o');$event.httpSampleId=$http.sampleId
            $event.firstHttpFromPauseMs=[int]($http.at-$start).TotalMilliseconds
        }
        $event.apiChecks=$checks
        $ready=[DateTimeOffset]$event.unpausedAt;$deadline=$ready.AddSeconds(45);$mqtt=$null
        do {
            Check-Collector
            $mqtt=Read-Acks $ready|Where-Object via -eq 'MQTT'|Select-Object -First 1
            if($mqtt){break};$state.phase='WAITING_FOR_MQTT';Save-State;Start-Sleep -Milliseconds 250
        }while([DateTimeOffset]::Now -lt $deadline)
        if($mqtt){
            $event.firstMqttAt=$mqtt.at.ToString('o');$event.mqttSampleId=$mqtt.sampleId
            $event.mqttFromResumeMs=[int]($mqtt.at-$ready).TotalMilliseconds
        }
        $event.observedThrough=[DateTimeOffset]::Now.ToString('o')
        $acks=@($baseline)+@(Read-Acks $start);$largestGap=0.0
        for($i=1;$i -lt $acks.Count;$i++){$largestGap=[Math]::Max($largestGap,($acks[$i].at-$acks[$i-1].at).TotalSeconds)}
        $largestGap=[Math]::Max($largestGap,([DateTimeOffset]$event.observedThrough-$acks[-1].at).TotalSeconds)
        $event.largestFreshAckGapSeconds=[Math]::Round($largestGap,3)
        $event.passed=[bool]$http -and [bool]$mqtt -and $event.firstHttpFromPauseMs -le 30000 -and $event.mqttFromResumeMs -le 30000 -and $largestGap -le 30
        $event|ConvertTo-Json -Compress|Add-Content (Join-Path $directory 'cycles.jsonl') -Encoding utf8
        $results += [pscustomobject]$event;$state.completed=$cycle;Save-State
        $event|ConvertTo-Json -Compress
        if(!$http){throw 'No fresh HTTP ACK while MQTT broker was paused'}
        if(!$mqtt){throw 'No fresh MQTT ACK after resume'}
        if(!$event.passed){throw 'Latency gate failed: HTTP fallback, MQTT return and fresh ACK gap must each be <=30s'}
        Start-Sleep -Seconds 10
    }
    $state.state='COMPLETED'
} catch {$state.state='FAILED';$state.error=$_.Exception.Message}
finally {
    if($paused -and $containerId){& $docker unpause $containerId|Out-Null;if($LASTEXITCODE -ne 0){$state.state='FAILED';$state.restorationError='Broker resume failed'}}
    $state.finishedAt=[DateTimeOffset]::Now.ToString('o');Save-State
    [ordered]@{state=$state.state;completed=$results.Count;planned=$Cycles;cycles=$results;error=$state.error}|ConvertTo-Json -Depth 6|Set-Content (Join-Path $directory 'summary.json') -Encoding utf8
}
if($state.state -ne 'COMPLETED'){Write-Error $state.error;exit 1}
