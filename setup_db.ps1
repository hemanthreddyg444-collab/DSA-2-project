# setup_db.ps1  —  SecureVote PostgreSQL Bootstrap Script
# Run this ONCE to create the 'securevote' database and schema.
#
# Usage:  .\setup_db.ps1 -Password "yourpassword"
#         .\setup_db.ps1          (will prompt for password)

param([string]$Password = "")

if ([string]::IsNullOrWhiteSpace($Password)) {
    $secPw = Read-Host "Enter PostgreSQL password for user 'postgres'" -AsSecureString
    $BSTR   = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($secPw)
    $Password = [System.Runtime.InteropServices.Marshal]::PtrToStringAuto($BSTR)
}

$PsqlBin = "C:\Program Files\PostgreSQL\18\bin\psql.exe"
if (-not (Test-Path $PsqlBin)) {
    $PsqlBin = "C:\Program Files\PostgreSQL\17\bin\psql.exe"
}
if (-not (Test-Path $PsqlBin)) {
    Write-Error "psql.exe not found. Check your PostgreSQL installation."
    exit 1
}

$env:PGPASSWORD = $Password

Write-Host "`n==> Creating database 'securevote'..." -ForegroundColor Cyan
& $PsqlBin -U postgres -c "CREATE DATABASE securevote;" 2>&1 | ForEach-Object { Write-Host "  $_" }

Write-Host "`n==> Running schema.sql..." -ForegroundColor Cyan
& $PsqlBin -U postgres -d securevote -f "schema.sql" 2>&1 | ForEach-Object { Write-Host "  $_" }

Write-Host "`n==> Updating db.properties with password..." -ForegroundColor Cyan
$props = Get-Content "db.properties" -Raw
$props = $props -replace "db\.password=.*", "db.password=$Password"
Set-Content "db.properties" $props
Write-Host "  db.properties updated."

Write-Host "`n==> Compiling SecureVote.java with PostgreSQL JDBC driver..." -ForegroundColor Cyan
& javac -cp ".;postgresql-42.7.4.jar" SecureVote.java 2>&1 | ForEach-Object { Write-Host "  $_" }
if ($LASTEXITCODE -ne 0) {
    Write-Error "Compilation failed. Fix errors above."
    exit 1
}

Write-Host "`n==> Starting SecureVote server..." -ForegroundColor Green
Write-Host "  Open http://localhost:8080 in your browser."
Write-Host "  Open pgAdmin and connect to localhost:5432, database: securevote`n"
& java -cp ".;postgresql-42.7.4.jar" SecureVote
