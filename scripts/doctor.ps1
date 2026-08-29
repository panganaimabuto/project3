# Diagnoses a console that will not accept the demo password, on Windows.
#
#   powershell -ExecutionPolicy Bypass -File scripts\doctor.ps1
#
# Checks the four things that actually cause it, in the order they bite.

$ErrorActionPreference = "Continue"
Write-Host "Job Scheduler - login diagnostics`n" -ForegroundColor Cyan

# 1. Is there a .env at all, and does it use CRLF?
if (-not (Test-Path ".env")) {
    Write-Host "[FAIL] No .env file. Run:  copy .env.example .env" -ForegroundColor Red
    exit 1
}
$bytes = [System.IO.File]::ReadAllBytes(".env")
if ($bytes -contains 13) {
    Write-Host "[WARN] .env uses CRLF line endings." -ForegroundColor Yellow
    Write-Host "       A trailing carriage return becomes part of the password value."
    Write-Host "       Fix:  (Get-Content .env -Raw) -replace \"`r`n\",\"`n\" | Set-Content -NoNewline .env"
    Write-Host "       Then: docker compose down -v ; docker compose up -d`n"
} else {
    Write-Host "[ok]   .env uses LF line endings" -ForegroundColor Green
}

# 2. Are the required values actually set?
$env_content = Get-Content ".env" -Raw
foreach ($key in @("POSTGRES_PASSWORD", "JWT_SECRET", "SPRING_PROFILES_ACTIVE")) {
    if ($env_content -match "(?m)^$key=(.+)$") {
        $value = $Matches[1].Trim()
        if ($key -eq "SPRING_PROFILES_ACTIVE" -and $value -notmatch "demo") {
            Write-Host "[FAIL] SPRING_PROFILES_ACTIVE is '$value' - without 'demo' no users are seeded," -ForegroundColor Red
            Write-Host "       so every login fails. Set SPRING_PROFILES_ACTIVE=demo`n"
        } elseif ($key -eq "JWT_SECRET" -and $value.Length -lt 32) {
            Write-Host "[FAIL] JWT_SECRET is under 32 bytes; the backend refuses to start.`n" -ForegroundColor Red
        } else {
            Write-Host "[ok]   $key is set" -ForegroundColor Green
        }
    } else {
        Write-Host "[FAIL] $key is missing from .env`n" -ForegroundColor Red
    }
}

# 3. Are the containers actually healthy?
Write-Host "`nContainers:" -ForegroundColor Cyan
docker compose ps --format "  {{.Service}}  {{.Status}}"

# 4. Does the API accept the demo password directly, bypassing the browser?
Write-Host "`nTesting login against the API directly..." -ForegroundColor Cyan
$pw = "admin123"
if ($env_content -match "(?m)^DEMO_ADMIN_PASSWORD=(.+)$") { $pw = $Matches[1].Trim() }
try {
    $body = @{ username = "admin"; password = $pw } | ConvertTo-Json
    $r = Invoke-RestMethod -Uri "http://localhost:8080/api/v1/auth/login" `
        -Method Post -Body $body -ContentType "application/json" -ErrorAction Stop
    Write-Host "[ok]   API login works. Role: $($r.role)" -ForegroundColor Green
    Write-Host "`n       The backend is fine, so the problem is in the browser."
    Write-Host "       Open the console at http://localhost:3000 exactly - not the"
    Write-Host "       machine name or IP. A Secure session cookie is dropped over"
    Write-Host "       plain HTTP on any address except localhost."
} catch {
    Write-Host "[FAIL] API rejected the demo password." -ForegroundColor Red
    Write-Host "       Most likely the database was seeded with a different password"
    Write-Host "       on a previous run. The seeder never updates an existing user."
    Write-Host "       Fix (this DELETES local data):  docker compose down -v ; docker compose up -d"
}
