param(
    [string]$Output='.build/firmware-host-tests',
    [string]$ArduinoJsonInclude='G:\Arduino\libraries\ArduinoJson\src'
)
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
$outputPath=[IO.Path]::GetFullPath($Output,$root)
if(!$outputPath.StartsWith($root+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)){throw 'Output must be inside project'}
$finder=Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio\Installer\vswhere.exe'
if(!(Test-Path -LiteralPath $finder)){throw 'MSVC C++ build tools are required'}
$vcvars=$null
foreach($installation in (& $finder -all -products '*' -property installationPath)){
    $candidate=Join-Path $installation 'VC\Auxiliary\Build\vcvars64.bat'
    if(Test-Path -LiteralPath $candidate){$vcvars=$candidate;break}
}
if(!$vcvars -or !(Test-Path -LiteralPath (Join-Path $ArduinoJsonInclude 'ArduinoJson.h'))){throw 'MSVC or ArduinoJson headers were not found'}
$harness=Join-Path $PSScriptRoot 'firmware_host_tests'
foreach($path in @($root,$outputPath,$vcvars,$ArduinoJsonInclude,$harness)){
    if($path -match '["%\r\n]'){throw 'Paths cannot contain cmd expansion or quote characters'}
}
$wifi=Join-Path $outputPath 'wifi';$mqtt=Join-Path $outputPath 'mqtt'
New-Item -ItemType Directory -Force $wifi,$mqtt|Out-Null
Copy-Item -LiteralPath (Join-Path $root 'ESP32_OLED_Test\TelemetryWifi.h'),(Join-Path $root 'ESP32_OLED_Test\TelemetryFlash.h'),(Join-Path $root 'ESP32_OLED_Test\TelemetryHealth.h') -Destination $wifi
Copy-Item -LiteralPath (Join-Path $root 'ESP32_OLED_Test\TelemetryMqttAsync.h'),(Join-Path $root 'ESP32_OLED_Test\TelemetryHealth.h') -Destination $mqtt
$runner=Join-Path $outputPath 'run.cmd'
$lines=@('@echo off','setlocal DisableDelayedExpansion','chcp 65001 >nul',('call "{0}" >nul' -f $vcvars),'if errorlevel 1 exit /b 1')
foreach($test in @(@('wifi','wifi_session.cpp',$wifi),@('mqtt','mqtt_owner.cpp',$mqtt),@('flash','flash_buffer.cpp',$wifi))){
    $base=Join-Path $outputPath $test[0]
    $lines += 'cl /nologo /std:c++17 /EHsc /W4 /WX /wd4244 /wd4267 /D_CRT_SECURE_NO_WARNINGS /I"{0}" /I"{1}" /I"{2}" "{3}" /Fo"{4}.obj" /Fe"{4}.exe"' -f $test[2],$harness,$ArduinoJsonInclude,(Join-Path $harness $test[1]),$base
    $lines += @('if errorlevel 1 exit /b 1',('"{0}.exe"' -f $base),'if errorlevel 1 exit /b 1')
}
foreach($policy in @('test_telemetry_health','test_wifi_recovery','test_live_recovery')) {
    $lines += 'cl /nologo /std:c++17 /EHsc /W4 /WX /wd4244 /wd4267 /wd4127 /constexpr:steps100000000 /c "{0}" /Fo"{1}.obj"' -f (Join-Path $PSScriptRoot ($policy+'.cpp')),(Join-Path $outputPath $policy)
    $lines += 'if errorlevel 1 exit /b 1'
}
$lines += 'exit /b 0'
$lines|Set-Content -LiteralPath $runner -Encoding utf8
$before=Get-Location
try {
    Set-Location -LiteralPath $root
    & cmd.exe /d /c $runner
    if($LASTEXITCODE -ne 0){throw 'Firmware host regression failed'}
} finally {Set-Location -LiteralPath $before}
[ordered]@{at=(Get-Date).ToString('o');state='PASS';scope='Unmodified production Wi-Fi/async headers with fake SDK, real ArduinoJson and concurrent threads';headers=@(Get-ChildItem $wifi,$mqtt -Filter '*.h' -File|ForEach-Object {[ordered]@{path=$_.FullName;sha256=(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()}})}|ConvertTo-Json -Depth 5|Set-Content (Join-Path $outputPath 'verification.json') -Encoding utf8
