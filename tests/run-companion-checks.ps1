# Compile and run the phone companion checks with a plain JDK (no Android SDK, no JUnit).
# Usage, from anywhere: ./tests/run-companion-checks.ps1 [-Jdk C:/path/to/jdk-17]
param([string]$Jdk)
$ErrorActionPreference = 'Stop'
$javac = 'javac'; $java = 'java'
if ($Jdk) { $javac = Join-Path $Jdk 'bin/javac'; $java = Join-Path $Jdk 'bin/java' }
Push-Location (Join-Path $PSScriptRoot '..')
try {
  $out = 'work-tests/companion'
  if (Test-Path $out) { Remove-Item -Recurse -Force $out }
  New-Item -ItemType Directory -Force $out | Out-Null
  $sources = @(Get-ChildItem launcher/src/com/chand/minimalhome/companion -Filter *.java | ForEach-Object FullName)
  $sources += (Resolve-Path tests/com/chand/minimalhome/companion/CompanionCheck.java).Path
  # --release 8 keeps the shared code to APIs that Android 9 (API 28) also provides.
  & $javac -Xlint:-options -encoding UTF-8 --release 8 -d $out @sources
  if ($LASTEXITCODE) { throw 'Compiling the companion checks failed' }
  & $java -cp $out com.chand.minimalhome.companion.CompanionCheck
  if ($LASTEXITCODE) { throw 'Companion checks failed' }
} finally { Pop-Location }
