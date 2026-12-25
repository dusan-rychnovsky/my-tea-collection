#requires -Version 5.1
param(
    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$Sender,
    [Parameter(Mandatory = $true)]
    [ValidateNotNullOrEmpty()]
    [string]$Recipients,
    [Security.SecureString]$AppPassword,
    [string]$JavaPath,
    [string]$DataDirectory = (Join-Path $env:LOCALAPPDATA 'MyTeaCollectionScraper')
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ([Environment]::OSVersion.Platform -ne [PlatformID]::Win32NT) {
    throw 'This setup requires Windows so the app password can be encrypted with DPAPI.'
}

$jarPath = Join-Path $PSScriptRoot 'tea-scraper.jar'
$runnerPath = Join-Path $PSScriptRoot 'Run-TeaScraper.ps1'
foreach ($path in @($jarPath, $runnerPath)) {
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "Missing installed file: $path"
    }
}
if ([string]::IsNullOrWhiteSpace($JavaPath)) {
    $JavaPath = (Get-Command java.exe -ErrorAction Stop).Source
}
$JavaPath = [IO.Path]::GetFullPath($JavaPath)
if (-not (Test-Path -LiteralPath $JavaPath -PathType Leaf)) {
    throw "Java executable not found: $JavaPath"
}
$DataDirectory = [IO.Path]::GetFullPath($DataDirectory)
$taskName = 'MyTeaCollectionScraper'
$description = 'Poll the Meetea news index and email new teas.'
$powershellPath = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
$existing = @(Get-ScheduledTask -TaskPath '\' | Where-Object { $_.TaskName -eq $taskName })
if ($existing.Count -gt 0) {
    if ($existing.Count -ne 1 -or $existing[0].Description -ne $description -or
        @($existing[0].Actions).Count -ne 1 -or
        $existing[0].Actions[0].Execute -ne $powershellPath -or
        -not $existing[0].Actions[0].Arguments.Contains($runnerPath)) {
        throw "An unrelated scheduled task already uses the name '$taskName'; it was not changed."
    }
}

if ($null -eq $AppPassword) {
    $AppPassword = Read-Host 'Gmail app password for the sender account' -AsSecureString
}
if ($AppPassword.Length -eq 0) {
    throw 'The Gmail app password must not be empty.'
}
[IO.Directory]::CreateDirectory($DataDirectory) | Out-Null
$configPath = Join-Path $DataDirectory 'mail.clixml'
$configuration = [pscustomobject]@{
    GmailCredential = [pscredential]::new($Sender, $AppPassword)
    Recipients = $Recipients
    JavaPath = $JavaPath
}
# Export-Clixml encrypts SecureString values for this Windows user and machine.
$staging = Join-Path $DataDirectory ([Guid]::NewGuid().ToString() + '.tmp')
try {
    $configuration | Export-Clixml -LiteralPath $staging -Depth 4 -Encoding UTF8
    $xml = [IO.File]::ReadAllText($staging).Replace("`r`n", "`n")
    [IO.File]::WriteAllText($staging, $xml, [Text.UTF8Encoding]::new($false))
    if (Test-Path -LiteralPath $configPath) {
        [IO.File]::Replace($staging, $configPath, $null)
    } else {
        [IO.File]::Move($staging, $configPath)
    }
} finally {
    if (Test-Path -LiteralPath $staging) {
        Remove-Item -LiteralPath $staging -ErrorAction Continue
    }
}

# Native Windows arguments must double trailing backslashes before a closing quote.
$escapedDataDirectory = $DataDirectory -replace '(\\+)$', '$1$1'
$arguments = '-NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File "{0}" -Notify -DataDirectory "{1}"' -f $runnerPath, $escapedDataDirectory
$action = New-ScheduledTaskAction -Execute $powershellPath -Argument $arguments -WorkingDirectory $PSScriptRoot
$now = Get-Date
$nextRun = $now.Date.AddHours($now.Hour + 1)
$trigger = New-ScheduledTaskTrigger -Once -At $nextRun -RepetitionInterval (New-TimeSpan -Hours 1)
$principal = New-ScheduledTaskPrincipal -UserId ([Security.Principal.WindowsIdentity]::GetCurrent().Name) -LogonType Interactive -RunLevel Limited
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
Register-ScheduledTask -TaskName $taskName -Description $description -Action $action -Trigger $trigger -Principal $principal -Settings $settings -Force | Out-Null

Write-Host "Configured task: $taskName"
Write-Host "Encrypted settings: $configPath"
Write-Host "Production state and logs: $DataDirectory"
Write-Host "First scheduled run: $nextRun; repeats every hour while you are logged in."
