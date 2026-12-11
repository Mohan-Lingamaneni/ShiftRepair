param()

$ErrorActionPreference = 'Stop'
$project = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$jdk = $env:JAVA_HOME
if ([string]::IsNullOrWhiteSpace($jdk)) { throw 'Set JAVA_HOME to JDK 27 before packaging.' }
$jdk = [System.IO.Path]::GetFullPath($jdk)
$jpackage = Join-Path $jdk 'bin\jpackage.exe'
if (-not (Test-Path -LiteralPath $jpackage)) { throw "jpackage.exe was not found in $jdk" }

$target = Join-Path $project 'target'
if (Test-Path -LiteralPath $target) {
    $savedData = Get-ChildItem -LiteralPath $target -Recurse -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match '\.(db|sqlite|sqlite3)(-wal|-shm|-journal)?$' } |
        Select-Object -First 1
    if ($savedData) { throw "Refusing to clean target because it contains a database: $($savedData.FullName)" }
}

Push-Location $project
try {
    & mvn -B clean package '-DskipTests'
    if ($LASTEXITCODE -ne 0) { throw 'Maven package failed.' }

    $input = Join-Path $target 'windows-package-input'
    New-Item -ItemType Directory -Path $input -Force | Out-Null
    & mvn -B 'org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies' `
        '-DincludeScope=runtime' "-DoutputDirectory=$input"
    if ($LASTEXITCODE -ne 0) { throw 'Runtime dependency copy failed.' }
    Copy-Item -LiteralPath (Join-Path $target 'shift-repair-1.0-SNAPSHOT.jar') -Destination $input

    $destination = Join-Path $target 'windows distribution'
    New-Item -ItemType Directory -Path $destination -Force | Out-Null
    & $jpackage --type app-image --name ShiftRepair --dest $destination --input $input `
        --main-jar 'shift-repair-1.0-SNAPSHOT.jar' --main-class 'com.shiftrepair.DesktopLauncher' `
        --java-options '-Dshiftrepair.mode=operational' `
        --java-options '--enable-native-access=ALL-UNNAMED' `
        --add-modules 'java.desktop,java.sql,java.xml,java.naming,java.management,java.scripting,jdk.unsupported'
    if ($LASTEXITCODE -ne 0) { throw 'jpackage app-image failed.' }

    $guideDirectory = Join-Path $destination 'ShiftRepair\docs'
    New-Item -ItemType Directory -Path $guideDirectory -Force | Out-Null
    Copy-Item -LiteralPath (Join-Path $project 'README.md') -Destination (Join-Path $destination 'ShiftRepair')
    Copy-Item -LiteralPath (Join-Path $project 'docs\USER_GUIDE.md') -Destination $guideDirectory
    Copy-Item -LiteralPath (Join-Path $project 'docs\authentication-backend.md') -Destination $guideDirectory

    Write-Output "Portable app: $(Join-Path $destination 'ShiftRepair\ShiftRepair.exe')"
} finally {
    Pop-Location
}
