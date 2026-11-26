$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
New-Item -ItemType Directory -Force -Path out | Out-Null
javac -encoding UTF-8 -d out src/main/java/AudioConnect.java
java -cp out AudioConnect
