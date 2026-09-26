param([switch]$Tiny, [int]$Port = 8080)
$ErrorActionPreference = 'Stop'
$jar = Join-Path $PSScriptRoot 'target/blog-backend-0.0.1-SNAPSHOT.jar'
if (-not (Test-Path -LiteralPath $jar)) { throw 'Run .\mvn-local.ps1 package first.' }
$launchArgs = @('-jar', $jar, "--server.port=$Port")
if ($Tiny) { $launchArgs += '--spring.profiles.active=tiny' }
& java @launchArgs
exit $LASTEXITCODE
