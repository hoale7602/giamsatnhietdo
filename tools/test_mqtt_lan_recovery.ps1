param([string]$ModulePath='')
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
if(!$ModulePath){$ModulePath=Join-Path $root 'scripts\mqtt-local-network.ps1'}
. $ModulePath
function Assert-Equal($Actual,$Expected,[string]$Message){if($Actual -ne $Expected){throw "$Message (actual=$Actual expected=$Expected)"}}
$tests=0
$state=@{Candidate='';Since=0L;NextRepair=0L}
Assert-Equal (Get-LocalMqttRepairDecision $state '' 'old' 0 $false) 'WAIT' 'Missing LAN must not rebind'
Assert-Equal (Get-LocalMqttRepairDecision $state 'temporary' 'old' 1000 $false) 'WAIT' 'First sighting is not stable'
Assert-Equal (Get-LocalMqttRepairDecision $state 'old' 'old' 2000 $true) 'READY' 'Transient network must not recreate healthy broker'
$tests++
Assert-Equal (Get-LocalMqttRepairDecision $state 'new' 'old' 3000 $false) 'WAIT' 'New network must settle'
Assert-Equal (Get-LocalMqttRepairDecision $state 'new' 'old' 17999 $false) 'WAIT' 'Do not rebind before 15 seconds'
Assert-Equal (Get-LocalMqttRepairDecision $state 'new' 'old' 18000 $false) 'REPAIR' 'Stable new network must repair'
$tests++
$state=@{Candidate='same';Since=0L;NextRepair=0L;FailedChecks=2}
Assert-Equal (Get-LocalMqttRepairDecision $state 'same' 'same' 30000 $false) 'WAIT' 'Two missing listener checks must not rebind'
$state.FailedChecks=3
Assert-Equal (Get-LocalMqttRepairDecision $state 'same' 'same' 30000 $false) 'REPAIR' 'Created/stopped broker must repair even when LAN key is unchanged'
$state.NextRepair=60000L
Assert-Equal (Get-LocalMqttRepairDecision $state 'same' 'same' 59999 $false) 'WAIT' 'Failed repair must back off'
Assert-Equal (Get-LocalMqttRepairDecision $state 'same' 'same' 60000 $false) 'REPAIR' 'Failed repair must be retried'
Assert-Equal (Get-LocalMqttRepairDecision $state 'same' 'same' 30001 $true) 'READY' 'Externally recovered broker does not need another restart'
$tests++

# Exercise initialization with harmless dependency substitutes, never Docker or credentials.
$env:MQTT_ENABLED='true';$env:MQTT_AUTO_LAN='true';$env:MQTT_BIND_ADDRESS='192.168.1.46';$env:MQTT_URI='ssl://192.168.1.46:8883'
$ProjectRoot=$root
$script:setupCalls=0;$script:certificateValid=$true;$script:brokerReady=$true;$script:missingLan=$false;$script:moveAfterRead=$false;$script:lanReads=0;$script:setupFails=$false
function Get-LocalMqttLan {
    if($script:missingLan){return}
    $script:lanReads++
    [pscustomobject]@{IPAddress=$(if($script:moveAfterRead -and $script:lanReads -gt 1){'192.168.1.10'}else{'192.168.1.46'});InterfaceIndex=12;PrefixLength=24}
}
function Get-NetConnectionProfile {[pscustomobject]@{Name='DINH';NetworkCategory='Private'}}
function Test-LocalMqttCertificate([string]$Address){return $script:certificateValid}
function Test-LocalMqttBroker([string]$Address){return $script:brokerReady}
function Import-LocalEnvironment {}
function Invoke-LocalMqttSetup([string]$Address){$script:setupCalls++;Assert-Equal $Address '192.168.1.46' 'Repair must use actual LAN';if($script:setupFails){throw 'Injected setup failure'};$script:certificateValid=$true;$script:brokerReady=$true}
$lan=Initialize-LocalMqttNetwork
Assert-Equal $script:setupCalls 0 'Healthy startup must not recreate broker'
Assert-Equal $lan.IPAddress '192.168.1.46' 'Healthy startup must retain LAN'
$tests++
$script:certificateValid=$false;$script:setupCalls=0
$lan=Initialize-LocalMqttNetwork
Assert-Equal $script:setupCalls 1 'Wrong certificate must repair even when .env already has correct IP'
Assert-Equal $lan.NetworkProfile 'DINH|Private' 'Verified profile must be returned'
$tests++
$script:certificateValid=$false;$script:setupCalls=0;$script:setupFails=$true;$caught=$false
try{Initialize-LocalMqttNetwork|Out-Null}catch{$caught=$true}
Assert-Equal $caught $true 'Failed setup must not return a ready LAN'
$script:setupFails=$false
$lan=Initialize-LocalMqttNetwork
Assert-Equal $script:setupCalls 2 'Same-IP initialization must retry setup after failure'
Assert-Equal $lan.IPAddress '192.168.1.46' 'Retry must return only verified LAN'
$tests++
$script:missingLan=$true;$script:setupCalls=0;$caught=$false
try{Initialize-LocalMqttNetwork|Out-Null}catch{$caught=$true}
Assert-Equal $caught $true 'Missing LAN must fail before mutation'
Assert-Equal $script:setupCalls 0 'Missing LAN must not run setup'
$tests++
$script:missingLan=$false;$script:moveAfterRead=$true;$script:lanReads=0;$caught=$false
try{Initialize-LocalMqttNetwork|Out-Null}catch{$caught=$true}
Assert-Equal $caught $true 'LAN changed during setup must not be advertised as ready'
$tests++
Write-Output "PASS: $tests MQTT LAN recovery scenarios; no production mutation"
