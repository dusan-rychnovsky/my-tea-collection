#requires -Version 5.1
param(
    [switch]$Notify,
    [switch]$Help,
    [Uri]$IndexUrl = 'https://store.meetea.cz/novinky/',
    [string]$DataDirectory = (Join-Path $env:LOCALAPPDATA 'MyTeaCollectionScraper')
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ([Environment]::OSVersion.Platform -ne [PlatformID]::Win32NT) {
    throw 'This launcher requires Windows to read the encrypted mail configuration.'
}
if ($Help -and $Notify) {
    throw 'Choose either -Help or -Notify.'
}
if (-not $Help -and (-not $IndexUrl.IsAbsoluteUri -or $IndexUrl.Scheme -notin @('http', 'https'))) {
    throw 'IndexUrl must be an absolute HTTP(S) URL.'
}
$DataDirectory = [IO.Path]::GetFullPath($DataDirectory)
$jarPath = Join-Path $PSScriptRoot 'tea-scraper.jar'
$configPath = Join-Path $DataDirectory 'mail.clixml'
foreach ($path in @($jarPath, $configPath)) {
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        throw "Missing file '$path'; run Configure-TeaScraper.ps1 first."
    }
}
$configuration = Import-Clixml -LiteralPath $configPath
if (-not $configuration.PSObject.Properties['JavaPath'] -or
    -not (Test-Path -LiteralPath $configuration.JavaPath -PathType Leaf)) {
    throw 'The configured Java executable is missing; run Configure-TeaScraper.ps1 again.'
}
$stateDirectory = Join-Path $DataDirectory 'state'
$logDirectory = Join-Path $DataDirectory 'logs'
[IO.Directory]::CreateDirectory($stateDirectory) | Out-Null
[IO.Directory]::CreateDirectory($logDirectory) | Out-Null
$utf8 = [Text.UTF8Encoding]::new($false)
$startInfo = [Diagnostics.ProcessStartInfo]::new()
$startInfo.FileName = $configuration.JavaPath
$startInfo.WorkingDirectory = $stateDirectory
$startInfo.UseShellExecute = $false
$startInfo.CreateNoWindow = $true
$startInfo.RedirectStandardOutput = $true
$startInfo.RedirectStandardError = $true
$startInfo.StandardOutputEncoding = $utf8
$startInfo.StandardErrorEncoding = $utf8
$startInfo.Arguments = '-Dfile.encoding=UTF-8 -jar "{0}"' -f $jarPath
if ($Help) {
    $startInfo.Arguments += ' --help'
} else {
    $startInfo.Arguments += ' --index "{0}"' -f $IndexUrl.AbsoluteUri
}
if ($Notify) {
    if (-not $configuration.PSObject.Properties['GmailCredential'] -or
        $configuration.GmailCredential -isnot [pscredential] -or
        -not $configuration.PSObject.Properties['Recipients'] -or
        [string]::IsNullOrWhiteSpace($configuration.Recipients)) {
        throw 'Invalid encrypted mail configuration; run Configure-TeaScraper.ps1 again.'
    }
    $startInfo.Arguments += ' --notify'
    $startInfo.EnvironmentVariables['TEA_GMAIL_ADDRESS'] = $configuration.GmailCredential.UserName
    $startInfo.EnvironmentVariables['TEA_GMAIL_APP_PASSWORD'] = $configuration.GmailCredential.GetNetworkCredential().Password
    $startInfo.EnvironmentVariables['TEA_NOTIFY_TO'] = $configuration.Recipients
}

$process = [Diagnostics.Process]::new()
try {
    $process.StartInfo = $startInfo
    $process.Start() | Out-Null
    $stdoutTask = $process.StandardOutput.ReadToEndAsync()
    $stderrTask = $process.StandardError.ReadToEndAsync()
    $process.WaitForExit()
    $stdout = $stdoutTask.GetAwaiter().GetResult()
    $stderr = $stderrTask.GetAwaiter().GetResult()
    $exitCode = $process.ExitCode
    $now = Get-Date
    $logPath = Join-Path $logDirectory ($now.ToString('yyyy-MM-dd') + '.log')
    $record = "{0} exit={1}`n{2}{3}" -f $now.ToString('o'), $exitCode, $stdout, $stderr
    $record = $record.Replace("`r`n", "`n").Replace("`r", "`n")
    [IO.File]::AppendAllText($logPath, $record, $utf8)
    [Console]::Out.Write($stdout)
    [Console]::Error.Write($stderr)
} finally {
    $process.Dispose()
}
exit $exitCode
