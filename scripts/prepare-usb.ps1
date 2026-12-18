$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
function Invoke-ExamDocker {
    & docker @args
    if ($LASTEXITCODE -ne 0) { throw "Docker failed: $args" }
}
$env:COMPOSE_PARALLEL_LIMIT = '1'
$env:MAVEN_BASE = 'maven:3.9-eclipse-temurin-21'
$env:MAVEN_FLAGS = '-B'
Invoke-ExamDocker compose -f compose.jenkins.yaml build
Invoke-ExamDocker compose pull --ignore-buildable --policy missing
Invoke-ExamDocker pull eclipse-temurin:21-jre
Invoke-ExamDocker build --target offline-maven -t exam/maven:offline .
Invoke-ExamDocker compose build
$images = @(Invoke-ExamDocker compose config --images | Sort-Object -Unique)
New-Item -ItemType Directory -Force offline | Out-Null
Invoke-ExamDocker image save -o offline/images.tar exam/jenkins:local exam/maven:offline eclipse-temurin:21-jre @images
Write-Output 'Ready. Copy the project and offline/images.tar to USB.'
