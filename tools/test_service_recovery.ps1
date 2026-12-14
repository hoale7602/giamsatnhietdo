param(
    [Parameter(Mandatory=$true)][ValidateSet('Broker','Api')][string]$Mode,
    [Parameter(Mandatory=$true)][string]$SerialDirectory,
    [Parameter(Mandatory=$true)][string]$Output,
    [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$BackendSha256,
    [ValidateRange(1,20)][int]$Cycles=20,
    [ValidateRange(5,120)][int]$OutageSeconds=5
)
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $root
$directory=[IO.Path]::GetFullPath($Output)
$serial=[IO.Path]::GetFullPath((Join-Path $SerialDirectory 'serial.log'))
$serialStatus=[IO.Path]::GetFullPath((Join-Path $SerialDirectory 'status.json'))
if(!$directory.StartsWith($root+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){throw 'Output must be inside project'}
New-Item -ItemType Directory -Path $directory -Force|Out-Null
if(Test-Path (Join-Path $directory 'status.json')){throw 'Choose a new test directory'}
$docker='C:\Program Files\Docker\Docker\resources\bin\docker.exe'
$container='cambiennhietdo-mosquitto-1'
$artifact=Join-Path $root 'backend\target\temperature-monitor-1.0.0.jar'
$shell=(Get-Command pwsh).Source
$state=[ordered]@{state='RUNNING';mode=$Mode;pid=$PID;startedAt=[DateTimeOffset]::Now.ToString('o');planned=$Cycles;completed=0;unexpectedResets=0;outageSeconds=$OutageSeconds}
$results=@();$serviceStopped=$false
function Save-State {
    $state.updatedAt=[DateTimeOffset]::Now.ToString('o')
    $temporary=Join-Path $directory 'status.tmp'
    $state|ConvertTo-Json|Set-Content -LiteralPath $temporary -Encoding utf8
    for($attempt=0;$attempt -lt 4;$attempt++){
        try{Move-Item -LiteralPath $temporary -Destination (Join-Path $directory 'status.json') -Force;return}
        catch [IO.IOException],[UnauthorizedAccessException]{if($attempt -eq 3){throw};Start-Sleep -Milliseconds 50}
    }
}
function Check-Collector {
    if(Test-Path (Join-Path $directory 'STOP')){throw 'Stopped by STOP marker'}
    $collector=Get-Content -LiteralPath $serialStatus -Raw|ConvertFrom-Json
    if($collector.state -ne 'RECORDING' -or ([DateTimeOffset]::Now-[DateTimeOffset]$collector.updatedAt).TotalSeconds -gt 10){throw 'A current independent serial collector is required'}
}
function Get-Events([DateTimeOffset]$After) {
    $replay=$false
    foreach($line in (Get-Content -LiteralPath $serial)){
        if($line -match '\[serial\] LOG_BEGIN'){$replay=$true;continue}
        if($line -match '^(\S+) \[serial\] (LOG_END|rst:|ESP-ROM:|ets )'){
            $at=[DateTimeOffset]$Matches[1];$kind=$Matches[2];$replay=$false
            if($kind -ne 'LOG_END' -and $at -ge [DateTimeOffset]$state.startedAt){throw 'Unexpected MCU reset during controlled service tests'}
            continue
        }
        if($replay){continue}
        if($line -match '^(\S+) \[serial\] .*\[DELIVERY\] id=([a-f0-9]{32}-\d+) code=200 via=(MQTT|HTTP) ageMs=(\d+)'){
            $at=[DateTimeOffset]$Matches[1]
            if($at -ge $After -and [int]$Matches[4] -lt 10000){[pscustomobject]@{at=$at;sampleId=$Matches[2];via=$Matches[3];ageMs=[int]$Matches[4]}}
        }
    }
}
function Get-ApiOwner {
    if((Get-FileHash -LiteralPath $artifact -Algorithm SHA256).Hash -ne $BackendSha256){throw 'API artifact changed'}
    $owners=@(Get-NetTCPConnection -State Listen -LocalPort 8080 -ErrorAction SilentlyContinue|Select-Object -ExpandProperty OwningProcess -Unique)
    if(!$owners.Count){return $null}
    if($owners.Count -ne 1){throw 'Unexpected API listener ownership'}
    $process=Get-CimInstance Win32_Process -Filter "ProcessId=$($owners[0])"
    if($process.Name -ne 'java.exe' -or !$process.CommandLine.Contains($artifact)){throw 'Refusing to stop an unrelated API process'}
    return $process.ProcessId
}
function Start-Api([string]$Label) {
    if(Get-ApiOwner){return}
    $launcher=Start-Process -FilePath $shell -ArgumentList @('-NoProfile','-File',(Join-Path $root 'scripts\start-local.ps1'),'-Diagnostics') -WorkingDirectory $root -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $directory "$Label.out.log") -RedirectStandardError (Join-Path $directory "$Label.err.log")
    $state.launcherPid=$launcher.Id
}
function Wait-Ready {
    $deadline=[DateTimeOffset]::Now.AddSeconds(75)
    do {
        $ready=$false
        if($Mode -eq 'Broker'){
            $tcp=[Net.Sockets.TcpClient]::new()
            try{$task=$tcp.ConnectAsync('127.0.0.1',8884);$ready=$task.Wait(1000) -and $tcp.Connected}catch{}finally{$tcp.Dispose()}
        }else{
            try{$response=Invoke-WebRequest 'http://127.0.0.1:8080/' -TimeoutSec 2;$ready=$response.StatusCode -eq 200}catch{}
        }
        if($ready){return [DateTimeOffset]::Now}
        if([DateTimeOffset]::Now -gt $deadline){throw 'Service did not become ready in 75 seconds'}
        Start-Sleep -Milliseconds 250
    }while($true)
}
try{
    Check-Collector
    if($Mode -eq 'Broker'){
        $name=& $docker inspect --format '{{.Name}}' $container
        if($LASTEXITCODE -ne 0 -or $name -ne '/cambiennhietdo-mosquitto-1'){throw 'Unexpected broker container'}
    }elseif(!(Get-ApiOwner)){throw 'Expected running API before fault test'}
    Save-State
    for($cycle=1;$cycle -le $Cycles;$cycle++){
        Check-Collector
        $deadline=[DateTimeOffset]::Now.AddSeconds(75)
        while(!@(Get-Events ([DateTimeOffset]::Now.AddSeconds(-10))).Count){
            Check-Collector
            if([DateTimeOffset]::Now -gt $deadline){throw 'No fresh baseline ACK between faults'}
            Start-Sleep -Seconds 1
        }
        $event=[ordered]@{mode=$Mode;cycle=$cycle;intentionalFault=$true;stoppedAt=[DateTimeOffset]::Now.ToString('o')}
        $state.currentCycle=$cycle;$state.phase='STOPPING';Save-State
        [ordered]@{phase='BEFORE_STOP';mode=$Mode;cycle=$cycle;at=$event.stoppedAt;intentional=$true}|ConvertTo-Json -Compress|Add-Content (Join-Path $directory 'events.jsonl') -Encoding utf8
        if($Mode -eq 'Broker'){
            & $docker stop -t 3 $container|Out-Null
            if($LASTEXITCODE -ne 0){throw 'Broker stop failed'}
        }else{
            $ownerId=Get-ApiOwner
            if(!$ownerId){throw 'API stopped outside this test'}
            Stop-Process -Id $ownerId
            Wait-Process -Id $ownerId -Timeout 15 -ErrorAction SilentlyContinue
        }
        $serviceStopped=$true
        $state.phase='OUTAGE';Save-State
        for($second=0;$second -lt $OutageSeconds;$second++){Check-Collector;if($second%5 -eq 0){Save-State};Start-Sleep -Seconds 1}
        if($Mode -eq 'Broker'){
            & $docker start $container|Out-Null
            if($LASTEXITCODE -ne 0){throw 'Broker start failed'}
        }else{Start-Api "api-cycle-$cycle"}
        $serviceStopped=$false
        $state.phase='STARTING';Save-State
        $readyAt=Wait-Ready
        $event.readyAt=$readyAt.ToString('o')
        $state.phase='WAITING_FOR_ACK';Save-State
        [ordered]@{phase='SERVICE_READY';mode=$Mode;cycle=$cycle;at=$event.readyAt;intentional=$true}|ConvertTo-Json -Compress|Add-Content (Join-Path $directory 'events.jsonl') -Encoding utf8
        $event.readyDefinition=if($Mode -eq 'Broker'){'TCP listener accepts a new connection; not an MQTT application probe'}else{'HTTP GET / returns 200; SQL is monitored independently'}
        $ack=$null;$firstAny=$null;$deadline=$readyAt.AddSeconds(30)
        do{
            Check-Collector
            $events=@(Get-Events $readyAt)
            if($events.Count){$firstAny=$events[0]}
            $ack=if($Mode -eq 'Broker'){$events|Where-Object via -eq 'MQTT'|Select-Object -First 1}else{$firstAny}
            if($ack){break}
            Start-Sleep -Milliseconds 250
        }while([DateTimeOffset]::Now -lt $deadline)
        $event.recovered=[bool]$ack
        if($firstAny){$event.firstAnyAckAt=$firstAny.at.ToString('o');$event.firstAnyRecoveryMs=[int]($firstAny.at-$readyAt).TotalMilliseconds}
        if($ack){$event.ackAt=$ack.at.ToString('o');$event.sampleId=$ack.sampleId;$event.ageMs=$ack.ageMs;$event.via=$ack.via;$event.recoveryMs=[int]($ack.at-$readyAt).TotalMilliseconds}
        $event|ConvertTo-Json -Compress|Add-Content (Join-Path $directory 'cycles.jsonl') -Encoding utf8
        $results+=([pscustomobject]$event)
        $state.completed=$cycle;Save-State
        if(!$ack){throw 'No fresh target application ACK within 30 seconds after service ready'}
        Start-Sleep -Seconds 10
    }
    $state.state='COMPLETED'
}catch{
    $state.state='FAILED';$state.error=$_.Exception.Message
    if($state.error -like 'Unexpected MCU reset*'){$state.unexpectedResets++}
}finally{
    try{
        if($Mode -eq 'Broker'){
            & $docker start $container|Out-Null
            if($LASTEXITCODE -ne 0){throw 'Broker final restoration failed'}
        }else{Start-Api 'api-final-restore'}
        $state.restoredReadyAt=(Wait-Ready).ToString('o')
    }catch{$state.state='FAILED';$state.restorationError=$_.Exception.Message}
    $state.finishedAt=[DateTimeOffset]::Now.ToString('o');Save-State
    $times=@($results|Where-Object recovered|Select-Object -ExpandProperty recoveryMs|Sort-Object)
    $summary=[ordered]@{state=$state.state;mode=$Mode;planned=$Cycles;attempted=$results.Count;recovered=$times.Count;unexpectedResets=$state.unexpectedResets;p95Ms=$null;maxMs=$null;latencyGatePassed=$false}
    if($times.Count){$summary.p95Ms=$times[[Math]::Ceiling($times.Count*.95)-1];$summary.maxMs=$times[-1];$summary.latencyGatePassed=$times.Count -eq $Cycles -and $summary.maxMs -le 30000}
    $summary|ConvertTo-Json|Set-Content (Join-Path $directory 'summary.json') -Encoding utf8
    $summary|ConvertTo-Json
}
if($state.state -ne 'COMPLETED'){exit 1}
