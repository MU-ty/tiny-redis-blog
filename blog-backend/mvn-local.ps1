# Run with: .\mvn-local.ps1 test / package / spring-boot:run
$ErrorActionPreference = 'Stop'
$maven = Get-Command mvn.cmd -ErrorAction SilentlyContinue
if ($maven) {
    $mavenPath = $maven.Source
} else {
    $candidate = Get-ChildItem 'C:\Program Files\JetBrains\IntelliJ IDEA*\plugins\maven\lib\maven3\bin\mvn.cmd' -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $candidate) { throw 'Install Maven 3.6.3+, or configure IntelliJ IDEA bundled Maven.' }
    $mavenPath = $candidate.FullName
}
Push-Location $PSScriptRoot
try {
    # Pass an explicit user repository because some embedded terminals expose
    # an incorrect Java user.home (for example C:\), which Maven cannot write.
    $localRepository = if ($env:MAVEN_REPO_LOCAL) {
        $env:MAVEN_REPO_LOCAL
    } else {
        Join-Path ([Environment]::GetFolderPath('UserProfile')) '.m2\repository'
    }
    & $mavenPath "-Dmaven.repo.local=$localRepository" @args
    $result = $LASTEXITCODE
} finally { Pop-Location }
exit $result
