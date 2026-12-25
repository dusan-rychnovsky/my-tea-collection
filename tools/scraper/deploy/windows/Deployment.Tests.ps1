#requires -Version 5.1
$jarPath = $env:TEA_SCRAPER_TEST_JAR
if ([string]::IsNullOrWhiteSpace($jarPath) -or -not (Test-Path -LiteralPath $jarPath -PathType Leaf)) {
    throw 'Set TEA_SCRAPER_TEST_JAR to the assembled tea-scraper.jar before running these tests.'
}
$sourceDirectory = $PSScriptRoot
$powershellPath = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
$javaPath = (Get-Command java.exe -ErrorAction Stop).Source
$password = 'abcdefghijklmnop'

Describe 'Windows production deployment' {
    $installDirectory = Join-Path $TestDrive 'installed app'
    New-Item -ItemType Directory -Path $installDirectory | Out-Null
    Copy-Item -LiteralPath $jarPath -Destination (Join-Path $installDirectory 'tea-scraper.jar')
    Copy-Item -LiteralPath (Join-Path $sourceDirectory 'Configure-TeaScraper.ps1'), (Join-Path $sourceDirectory 'Run-TeaScraper.ps1') -Destination $installDirectory
    $configure = Join-Path $installDirectory 'Configure-TeaScraper.ps1'
    $runner = Join-Path $installDirectory 'Run-TeaScraper.ps1'

    BeforeEach {
        $dataDirectory = Join-Path $TestDrive ([Guid]::NewGuid().ToString())
    }

    It 'encrypts mail settings and registers an hourly interactive-user task' {
        Mock Get-ScheduledTask { @() }
        Mock Register-ScheduledTask {}
        $secret = ConvertTo-SecureString $password -AsPlainText -Force
        & $configure -Sender 'sender@example.com' -Recipients 'recipient@example.com' -AppPassword $secret -JavaPath $javaPath -DataDirectory $dataDirectory
        $configPath = Join-Path $dataDirectory 'mail.clixml'
        $config = Import-Clixml -LiteralPath $configPath
        $config.GmailCredential.GetNetworkCredential().Password | Should Be $password
        $config.Recipients | Should Be 'recipient@example.com'
        [IO.File]::ReadAllText($configPath).Contains($password) | Should Be $false
        [IO.File]::ReadAllText($configPath).Contains("`r") | Should Be $false
        Assert-MockCalled Register-ScheduledTask -Times 1 -Exactly -Scope It -ParameterFilter {
            $Principal.LogonType -eq 'Interactive' -and
            $Trigger.Repetition.Interval -eq 'PT1H' -and
            $Action.Arguments.Contains('-Notify') -and
            -not $Action.Arguments.Contains('abcdefghijklmnop')
        }
    }

    It 'passes a data directory ending in a separator through native Windows arguments' {
        $probeDirectory = Join-Path $TestDrive 'probe app'
        New-Item -ItemType Directory -Path $probeDirectory | Out-Null
        $probeConfigure = Join-Path $probeDirectory 'Configure-TeaScraper.ps1'
        Copy-Item -LiteralPath $configure -Destination $probeConfigure
        New-Item -ItemType File -Path (Join-Path $probeDirectory 'tea-scraper.jar') | Out-Null
        $probe = @'
param([switch]$Notify, [string]$DataDirectory)
[IO.Path]::GetFullPath($DataDirectory)
'@
        [IO.File]::WriteAllText((Join-Path $probeDirectory 'Run-TeaScraper.ps1'), $probe, [Text.UTF8Encoding]::new($false))
        Mock Get-ScheduledTask { @() }
        $capturePath = Join-Path $probeDirectory 'arguments.txt'
        Mock Register-ScheduledTask {
            [IO.File]::WriteAllText($env:TEA_SCRAPER_TEST_ARGUMENT_CAPTURE, $Action[0].Arguments)
        }
        $secret = ConvertTo-SecureString $password -AsPlainText -Force
        $trailingDirectory = (Join-Path $dataDirectory 'production data') + '\'
        $previousCapture = $env:TEA_SCRAPER_TEST_ARGUMENT_CAPTURE
        try {
            $env:TEA_SCRAPER_TEST_ARGUMENT_CAPTURE = $capturePath
            & $probeConfigure -Sender 'sender@example.com' -Recipients 'recipient@example.com' -AppPassword $secret -JavaPath $javaPath -DataDirectory $trailingDirectory
        } finally {
            $env:TEA_SCRAPER_TEST_ARGUMENT_CAPTURE = $previousCapture
        }
        $scheduledArguments = [IO.File]::ReadAllText($capturePath)
        if ([string]::IsNullOrWhiteSpace($scheduledArguments)) {
            throw 'The scheduled action was not captured by the test.'
        }
        $startInfo = [Diagnostics.ProcessStartInfo]::new()
        $startInfo.FileName = $powershellPath
        $startInfo.Arguments = $scheduledArguments
        $startInfo.UseShellExecute = $false
        $startInfo.RedirectStandardOutput = $true
        $startInfo.RedirectStandardError = $true
        $process = [Diagnostics.Process]::new()
        try {
            $process.StartInfo = $startInfo
            $process.Start() | Out-Null
            $stdout = $process.StandardOutput.ReadToEndAsync()
            $stderr = $process.StandardError.ReadToEndAsync()
            $process.WaitForExit()
            $process.ExitCode | Should Be 0
            $stdout.GetAwaiter().GetResult().Trim() | Should Be ([IO.Path]::GetFullPath($trailingDirectory))
            $stderr.GetAwaiter().GetResult() | Should Be ''
        } finally {
            $process.Dispose()
        }
    }

    It 'does not replace an unrelated task with the same name' {
        Mock Get-ScheduledTask { [pscustomobject]@{ TaskName = 'MyTeaCollectionScraper'; Description = 'Unrelated task' } }
        Mock Register-ScheduledTask {}
        $secret = ConvertTo-SecureString $password -AsPlainText -Force
        { & $configure -Sender 'sender@example.com' -Recipients 'recipient@example.com' -AppPassword $secret -JavaPath $javaPath -DataDirectory $dataDirectory } | Should Throw 'unrelated scheduled task'
        Assert-MockCalled Register-ScheduledTask -Times 0 -Exactly -Scope It
        Test-Path -LiteralPath (Join-Path $dataDirectory 'mail.clixml') | Should Be $false
    }

    Context 'Failed configuration replacement' {
        It 'preserves the previous encrypted configuration when a replacement write fails' {
            Mock Get-ScheduledTask { @() }
            Mock Register-ScheduledTask {}
            $secret = ConvertTo-SecureString $password -AsPlainText -Force
            & $configure -Sender 'sender@example.com' -Recipients 'recipient@example.com' -AppPassword $secret -JavaPath $javaPath -DataDirectory $dataDirectory
            Mock Export-Clixml {
                [IO.File]::WriteAllText($LiteralPath, 'incomplete')
                throw 'simulated configuration write failure'
            }
            { & $configure -Sender 'sender@example.com' -Recipients 'other@example.com' -AppPassword $secret -JavaPath $javaPath -DataDirectory $dataDirectory } | Should Throw 'simulated configuration write failure'
            $config = Import-Clixml -LiteralPath (Join-Path $dataDirectory 'mail.clixml')
            $config.GmailCredential.GetNetworkCredential().Password | Should Be $password
            $config.Recipients | Should Be 'recipient@example.com'
            @(Get-ChildItem -LiteralPath $dataDirectory -Filter '*.tmp').Count | Should Be 0
            Assert-MockCalled Register-ScheduledTask -Times 1 -Exactly -Scope It
        }
    }

    It 'runs the standalone JAR from the independent state directory and logs a successful exit' {
        New-Item -ItemType Directory -Path $dataDirectory | Out-Null
        [pscustomobject]@{ JavaPath = $javaPath } | Export-Clixml -LiteralPath (Join-Path $dataDirectory 'mail.clixml')
        $output = & $powershellPath -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File $runner -Help -DataDirectory $dataDirectory 2>&1
        $LASTEXITCODE | Should Be 0
        ($output -join "`n") | Should Match '--notify'
        Test-Path -LiteralPath (Join-Path $dataDirectory 'state') | Should Be $true
        $log = @(Get-ChildItem -LiteralPath (Join-Path $dataDirectory 'logs') -File)
        $log.Count | Should Be 1
        [IO.File]::ReadAllText($log[0].FullName) | Should Match 'exit=0'
        [IO.File]::ReadAllText($log[0].FullName).Contains("`r") | Should Be $false
    }

    It 'passes encrypted mail settings to Java and preserves a failed app exit without exposing the password' {
        New-Item -ItemType Directory -Path $dataDirectory | Out-Null
        $secret = ConvertTo-SecureString $password -AsPlainText -Force
        [pscustomobject]@{
            JavaPath = $javaPath
            GmailCredential = [pscredential]::new('sender@example.com', $secret)
            Recipients = 'recipient@example.com,friend@example.com'
        } | Export-Clixml -LiteralPath (Join-Path $dataDirectory 'mail.clixml') -Depth 4
        $output = & $powershellPath -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File $runner -Notify -IndexUrl 'https://example.com/' -DataDirectory $dataDirectory 2>&1
        $LASTEXITCODE | Should Be 1
        ($output -join "`n") | Should Match 'index scraping is not supported for host: example.com'
        ($output -join "`n").Contains($password) | Should Be $false
        $log = @(Get-ChildItem -LiteralPath (Join-Path $dataDirectory 'logs') -File)
        [IO.File]::ReadAllText($log[0].FullName) | Should Match 'exit=1'
        [IO.File]::ReadAllText($log[0].FullName).Contains($password) | Should Be $false
    }

    It 'rejects plaintext mail configuration before starting the app' {
        New-Item -ItemType Directory -Path $dataDirectory | Out-Null
        [pscustomobject]@{
            JavaPath = $javaPath
            GmailCredential = $password
            Recipients = 'recipient@example.com'
        } | Export-Clixml -LiteralPath (Join-Path $dataDirectory 'mail.clixml')
        $output = & $powershellPath -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File $runner -Notify -DataDirectory $dataDirectory 2>&1
        $LASTEXITCODE | Should Be 1
        ($output -join "`n") | Should Match 'Invalid encrypted mail configuration'
        ($output -join "`n").Contains($password) | Should Be $false
    }

    It 'rejects the old singular configuration field without a compatibility fallback' {
        New-Item -ItemType Directory -Path $dataDirectory | Out-Null
        $secret = ConvertTo-SecureString $password -AsPlainText -Force
        [pscustomobject]@{
            JavaPath = $javaPath
            GmailCredential = [pscredential]::new('sender@example.com', $secret)
            Recipient = 'recipient@example.com'
        } | Export-Clixml -LiteralPath (Join-Path $dataDirectory 'mail.clixml') -Depth 4
        $output = & $powershellPath -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File $runner -Notify -DataDirectory $dataDirectory 2>&1
        $LASTEXITCODE | Should Be 1
        ($output -join "`n") | Should Match 'Invalid encrypted mail configuration'
        ($output -join "`n").Contains($password) | Should Be $false
    }
}
