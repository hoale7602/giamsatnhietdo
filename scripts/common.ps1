$ErrorActionPreference = 'Stop'
$ProjectRoot = Split-Path $PSScriptRoot -Parent
function Import-LocalEnvironment {
    $path = Join-Path $ProjectRoot '.env'
    if (!(Test-Path -LiteralPath $path)) { throw 'Chạy .\scripts\setup-local.ps1 trước để tạo cấu hình local.' }
    foreach ($line in Get-Content -LiteralPath $path -Encoding utf8) {
        if ($line -match '^([A-Z_][A-Z0-9_]*)=(.*)$') { [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2], 'Process') }
    }
    if ($env:GOOGLE_APPLICATION_CREDENTIALS -and ![IO.Path]::IsPathRooted($env:GOOGLE_APPLICATION_CREDENTIALS)) {
        $env:GOOGLE_APPLICATION_CREDENTIALS = Join-Path $ProjectRoot $env:GOOGLE_APPLICATION_CREDENTIALS
    }
}
function Use-Java21 {
    $candidates = @($env:JAVA_HOME) + @(Get-ChildItem -Path 'C:\Program Files\Java\jdk-21*','C:\Program Files\Eclipse Adoptium\jdk-21*' -Directory -ErrorAction SilentlyContinue | Select-Object -ExpandProperty FullName)
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath (Join-Path $candidate 'bin\javac.exe'))) {
            $version = & (Join-Path $candidate 'bin\javac.exe') -version 2>&1
            if ("$version" -match 'javac (21|2[2-5])\.') { $env:JAVA_HOME = $candidate; return }
        }
    }
    throw 'Cần cài JDK 21 và đặt JAVA_HOME đến thư mục JDK, không dùng Java 8.'
}
function Invoke-ProjectNpm {
    param([Parameter(ValueFromRemainingArguments=$true)][string[]]$Arguments)
    $npm = Get-Command npm.cmd -ErrorAction SilentlyContinue
    if ($npm) { & $npm.Source @Arguments }
    else {
        $node = Get-Command node -ErrorAction SilentlyContinue
        if (!$node) {
            $bundled = Join-Path $env:USERPROFILE '.cache\codex-runtimes\codex-primary-runtime\dependencies\node\bin\node.exe'
            if (!(Test-Path -LiteralPath $bundled)) { throw 'Cần cài Node.js 24.15 trở lên (nhánh 24 LTS).' }
            $node = Get-Item -LiteralPath $bundled
        }
        $nodePath = if ($node.Source) { $node.Source } else { $node.FullName }
        $env:PATH = (Split-Path $nodePath) + ';' + $env:PATH
        $npmCli = Join-Path $ProjectRoot '.tools\npm\package\bin\npm-cli.js'
        if (!(Test-Path -LiteralPath $npmCli)) {
            $tools = Join-Path $ProjectRoot '.tools'
            New-Item -ItemType Directory -Force -Path (Join-Path $tools 'npm') | Out-Null
            Invoke-WebRequest 'https://registry.npmjs.org/npm/-/npm-11.6.2.tgz' -UseBasicParsing -OutFile (Join-Path $tools 'npm.tgz')
            & tar -xzf (Join-Path $tools 'npm.tgz') -C (Join-Path $tools 'npm')
            if ($LASTEXITCODE -ne 0) { throw 'Không giải nén được npm.' }
        }
        & $nodePath $npmCli @Arguments
    }
    if ($LASTEXITCODE -ne 0) { throw 'Lệnh npm không thành công.' }
}
function Use-SqlWindowsAuth {
    $directory = Join-Path $ProjectRoot '.tools\sql-auth'
    $dll = Join-Path $directory 'mssql-jdbc_auth-12.10.2.x64.dll'
    if (!(Test-Path -LiteralPath $dll)) {
        New-Item -ItemType Directory -Force -Path $directory | Out-Null
        Invoke-WebRequest 'https://repo.maven.apache.org/maven2/com/microsoft/sqlserver/mssql-jdbc_auth/12.10.2.x64/mssql-jdbc_auth-12.10.2.x64.dll' -UseBasicParsing -OutFile $dll
    }
    $env:PATH = $directory + ';' + $env:PATH
}
