<#
.SYNOPSIS
    Landfall（见屿）一键演示启动：拉起 PostgreSQL/Redis、后端、种子数据与前端。

.DESCRIPTION
    按固定顺序执行，任一步失败都会明确停在对应阶段并打印日志位置：

      1. docker compose up -d --wait（PG + Redis，等健康检查）
      2. 启动后端（自动选择 JDK 21，等待 /api/v1/public/health 就绪）
      3. 灌入确定性演示种子（scripts/seed.ps1，默认走 docker compose 里的 psql）
      4. 启动用户端前端（Vite，--host 0.0.0.0，局域网可访问）
      5. 打印访问地址与演示账号

    已运行的服务会被复用，不会重复启动；种子脚本本身是幂等的，可以反复执行。

    ⚠️ 前提：
      - 本机已安装 Docker Desktop 且存在 postgres:16-alpine / redis:7-alpine 镜像（断网也可，镜像需已缓存）；
      - 已安装 JDK 21（脚本会依次尝试 -JavaHome、JAVA_HOME、常见安装目录，含 IntelliJ 自带 JBR）；
      - 已安装 Node >= 22 与 pnpm，且执行过 pnpm install（脚本会尝试 PATH 与 %APPDATA%\\npm 下的 pnpm.cmd）。

.PARAMETER BackendPort
    后端端口，默认 8080。

.PARAMETER FrontendPort
    前端端口，默认 5173。

.PARAMETER JavaHome
    显式指定 JDK 21 目录（其下应有 bin\\java.exe）。不传则自动探测。

.PARAMETER SkipFrontend
    不启动前端，只准备后端与种子数据。

.PARAMETER SkipSeed
    不灌种子（例如数据库里已有数据、只想重启服务）。

.PARAMETER NoHost
    前端只监听 localhost（默认监听 0.0.0.0，供手机/局域网访问）。

.PARAMETER SeedViaDocker
    种子通过 docker compose 里的 psql 执行（默认 true；本机没有 psql 时必须用它）。

.PARAMETER Stop
    停止本脚本启动的后端与前端，并执行 docker compose down（数据卷保留）。

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts/demo-up.ps1

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts/demo-up.ps1 -JavaHome 'D:\\develop\\Java\\idea\\jbr' -SkipSeed

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File scripts/demo-up.ps1 -Stop
#>
[CmdletBinding()]
param(
    [int]$BackendPort = 8080,
    [int]$FrontendPort = 5173,
    [string]$JavaHome = "",
    [switch]$SkipFrontend,
    [switch]$SkipSeed,
    [switch]$NoHost,
    [bool]$SeedViaDocker = $true,
    [switch]$Stop
)

$ErrorActionPreference = "Continue"
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$LogDir = Join-Path $env:TEMP "landfall-demo"
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null
$BackendLog = Join-Path $LogDir "backend.log"
$BackendErr = Join-Path $LogDir "backend.err"
$FrontendLog = Join-Path $LogDir "frontend.log"
$FrontendErr = Join-Path $LogDir "frontend.err"
$PidFile = Join-Path $LogDir "demo-pids.json"

function Write-Step([string]$Message) { Write-Host ""; Write-Host "==> $Message" -ForegroundColor Cyan }
function Write-Ok([string]$Message) { Write-Host "    [OK] $Message" -ForegroundColor Green }
function Write-Info([string]$Message) { Write-Host "    $Message" -ForegroundColor Gray }
function Write-Fail([string]$Message) {
    Write-Host "    [FAIL] $Message" -ForegroundColor Red
    Write-Host "    日志目录：$LogDir" -ForegroundColor Yellow
    exit 1
}

function Test-Health {
    try {
        $response = Invoke-WebRequest -Uri "http://localhost:$BackendPort/api/v1/public/health" -UseBasicParsing -TimeoutSec 3
        return ($response.StatusCode -eq 200 -and $response.Content -match '"code"\s*:\s*0')
    }
    catch { return $false }
}

function Test-Frontend {
    try {
        $response = Invoke-WebRequest -Uri "http://localhost:$FrontendPort/" -UseBasicParsing -TimeoutSec 3
        return ($response.StatusCode -eq 200)
    }
    catch { return $false }
}

function Test-PortInUse([int]$Port) {
    try {
        $client = New-Object System.Net.Sockets.TcpClient
        $client.Connect("127.0.0.1", $Port)
        $client.Close()
        return $true
    }
    catch { return $false }
}

function Resolve-Jdk21 {
    $candidates = @()
    if ($JavaHome) { $candidates += $JavaHome }
    if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
    $candidates += @(
        "D:\develop\Java\idea\jbr",
        (Join-Path $env:ProgramFiles "Eclipse Adoptium"),
        (Join-Path ${env:ProgramFiles(x86)} "Eclipse Adoptium"),
        (Join-Path $env:LOCALAPPDATA "Programs\Eclipse Adoptium"),
        (Join-Path $env:ProgramFiles "Java"),
        "D:\develop\Java"
    )
    $expanded = @()
    foreach ($candidate in $candidates) {
        if (-not (Test-Path $candidate)) { continue }
        if (Test-Path (Join-Path $candidate "bin\java.exe")) { $expanded += $candidate; continue }
        $expanded += (Get-ChildItem -Path $candidate -Directory -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -match "jdk-?21|jbr" } |
            Select-Object -ExpandProperty FullName)
    }
    foreach ($candidate in ($expanded | Select-Object -Unique)) {
        $java = Join-Path $candidate "bin\java.exe"
        if (-not (Test-Path $java)) { continue }
        # 优先读 JDK 自带的 release 文件，避免调用 java -version 触发原生命令错误
        $releaseFile = Join-Path $candidate "release"
        if (Test-Path $releaseFile) {
            $release = Get-Content $releaseFile -Raw
            if ($release -match 'JAVA_VERSION="21[.\"]') { return $candidate }
            continue
        }
        $version = (& $java -version 2>&1 | Select-Object -First 1)
        if ("$version" -match '"21\.') { return $candidate }
    }
    return $null
}

function Get-Pnpm {
    $command = Get-Command pnpm.cmd -ErrorAction SilentlyContinue
    if ($command) { return $command.Source }
    $fallback = Join-Path $env:APPDATA "npm\pnpm.cmd"
    if (Test-Path $fallback) { return $fallback }
    return $null
}

function Save-Pids($backendPid, $frontendPid) {
    $current = @{}
    if (Test-Path $PidFile) {
        try {
            $parsed = Get-Content $PidFile -Raw | ConvertFrom-Json
            foreach ($property in $parsed.PSObject.Properties) { $current[$property.Name] = $property.Value }
        }
        catch { $current = @{} }
    }
    if ($backendPid) { $current["backend"] = $backendPid }
    if ($frontendPid) { $current["frontend"] = $frontendPid }
    $current | ConvertTo-Json | Set-Content -LiteralPath $PidFile -Encoding utf8
}

# ---------------- 停止模式 ----------------
if ($Stop) {
    Write-Step "停止演示服务"
    if (Test-Path $PidFile) {
        $pids = Get-Content $PidFile -Raw | ConvertFrom-Json
        foreach ($name in @("backend", "frontend")) {
            $processId = $pids.$name
            if ($processId) {
                $process = Get-Process -Id $processId -ErrorAction SilentlyContinue
                if ($process) {
                    Stop-Process -Id $processId -Force
                    Write-Ok "已停止 $name（PID $processId）"
                }
            }
        }
        Remove-Item $PidFile -Force -ErrorAction SilentlyContinue
    }
    if (Get-Command docker -ErrorAction SilentlyContinue) {
        & docker compose -f (Join-Path $RepoRoot "docker-compose.yml") down 2>&1 | Out-Null
        Write-Ok "docker compose 已停止（数据卷保留）"
    }
    exit 0
}

# ---------------- 0. 环境检查 ----------------
Write-Step "环境检查"
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { Write-Fail "找不到 docker 命令，请先启动 Docker Desktop" }
$jdk = Resolve-Jdk21
if (-not $jdk) { Write-Fail "找不到 JDK 21。请用 -JavaHome 指定（例如 D:\develop\Java\idea\jbr）" }
Write-Ok "JDK 21：$jdk"
$pnpm = Get-Pnpm
if (-not $SkipFrontend -and -not $pnpm) { Write-Fail "找不到 pnpm.cmd，请先安装 Node >= 22 并执行 npm install -g pnpm" }
if (-not $SkipFrontend) {
    if (-not (Get-Command node.exe -ErrorAction SilentlyContinue) -and (Test-Path (Join-Path $env:ProgramFiles "nodejs"))) {
        $env:PATH = "$(Join-Path $env:ProgramFiles 'nodejs');$env:PATH"
    }
    if (-not (Test-Path (Join-Path $RepoRoot "frontend\node_modules"))) {
        Write-Fail "前端依赖未安装。请先执行：pnpm --dir frontend install"
    }
    Write-Ok "pnpm：$pnpm"
}

# ---------------- 1. 容器 ----------------
Write-Step "1/4 启动 PostgreSQL 与 Redis"
Push-Location $RepoRoot
try {
    & docker compose up -d --wait 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) {
        Write-Fail "docker compose up 失败（镜像是否已缓存？断网时需要本地已有 postgres:16-alpine / redis:7-alpine）"
    }
    Write-Ok "PG / Redis 已就绪"
}
finally { Pop-Location }

# ---------------- 2. 后端 ----------------
Write-Step "2/4 后端"
$backendPid = $null
if (Test-Health) {
    Write-Ok "后端已在 $BackendPort 运行，复用"
}
else {
    if (Test-PortInUse $BackendPort) {
        Write-Fail "端口 $BackendPort 已被其它进程占用，但健康检查不通过；请先释放该端口"
    }
    $env:JAVA_HOME = $jdk
    $env:PATH = "$(Join-Path $jdk 'bin');$env:PATH"
    Remove-Item $BackendLog, $BackendErr -ErrorAction SilentlyContinue
    try {
        $backendProcess = Start-Process -FilePath (Join-Path $RepoRoot "backend\mvnw.cmd") -ArgumentList "spring-boot:run" `
            -WorkingDirectory (Join-Path $RepoRoot "backend") `
            -RedirectStandardOutput $BackendLog -RedirectStandardError $BackendErr `
            -WindowStyle Hidden -PassThru
        $backendPid = $backendProcess.Id
    }
    catch { Write-Fail "无法启动后端：$($_.Exception.Message)" }
    Write-Info "后端 PID $backendPid，日志：$BackendLog"
    $deadline = (Get-Date).AddSeconds(240)
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 3
        if (Test-Health) { Write-Ok "后端已就绪：http://localhost:$BackendPort/api/v1/public/health"; break }
        if (-not (Get-Process -Id $backendPid -ErrorAction SilentlyContinue)) {
            $tail = if (Test-Path $BackendLog) { Get-Content $BackendLog -Tail 20 } else { @() }
            $tail | ForEach-Object { Write-Info $_ }
            Write-Fail "后端进程已退出，请查看 $BackendLog / $BackendErr"
        }
    }
    if (-not (Test-Health)) { Write-Fail "后端在 240 秒内未就绪，请查看 $BackendLog" }
}

# ---------------- 3. 种子 ----------------
Write-Step "3/4 演示种子"
if ($SkipSeed) {
    Write-Info "已跳过（-SkipSeed）"
}
else {
    $seedScript = Join-Path $RepoRoot "scripts\seed.ps1"
    if (-not (Test-Path $seedScript)) { Write-Fail "缺少 $seedScript（PR #57 合入后才在 dev 上；当前分支没有时请先合入或切换分支）" }
    $seedArgs = @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $seedScript)
    if ($SeedViaDocker) { $seedArgs += "-ViaDocker" }
    & (Get-Process -Id $PID).Path @seedArgs
    if ($LASTEXITCODE -ne 0) { Write-Fail "种子灌入失败（退出码 $LASTEXITCODE），请查看上方输出" }
    Write-Ok "种子灌入完成"
}

# ---------------- 4. 前端 ----------------
Write-Step "4/4 前端"
$frontendPid = $null
if ($SkipFrontend) {
    Write-Info "已跳过（-SkipFrontend）"
}
elseif (Test-Frontend) {
    Write-Ok "前端已在 $FrontendPort 运行，复用"
}
else {
    if (Test-PortInUse $FrontendPort) {
        Write-Fail "端口 $FrontendPort 已被其它进程占用，但页面检查不通过；请先释放该端口"
    }
    $env:PATH = "$env:APPDATA\npm;$env:PATH"
    $bindHost = if ($NoHost) { "127.0.0.1" } else { "0.0.0.0" }
    Remove-Item $FrontendLog, $FrontendErr -ErrorAction SilentlyContinue
    try {
        $frontendProcess = Start-Process -FilePath $pnpm `
            -ArgumentList @("exec", "vite", "--host", $bindHost, "--port", "$FrontendPort") `
            -WorkingDirectory (Join-Path $RepoRoot "frontend\apps\web-user") `
            -RedirectStandardOutput $FrontendLog -RedirectStandardError $FrontendErr `
            -WindowStyle Hidden -PassThru
        $frontendPid = $frontendProcess.Id
    }
    catch { Write-Fail "无法启动前端：$($_.Exception.Message)" }
    Write-Info "前端 PID $frontendPid，日志：$FrontendLog"
    $deadline = (Get-Date).AddSeconds(90)
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 2
        if (Test-Frontend) { break }
    }
    if (-not (Test-Frontend)) { Write-Fail "前端在 90 秒内未就绪，请查看 $FrontendLog / $FrontendErr" }
    Write-Ok "前端已就绪：http://localhost:$FrontendPort/"
}

Save-Pids $backendPid $frontendPid

# ---------------- 汇总 ----------------
Write-Step "演示环境已就绪"
Write-Host "  用户端（本机）： http://localhost:$FrontendPort/" -ForegroundColor White
if (-not $NoHost) {
    Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
        Where-Object {
            $_.IPAddress -notlike "127.*" -and $_.IPAddress -notlike "169.254.*" -and
            $_.InterfaceAlias -notlike "*VMware*" -and $_.InterfaceAlias -notlike "*WSL*" -and
            $_.InterfaceAlias -notlike "*Radmin*"
        } |
        ForEach-Object { Write-Host ("  用户端（局域网）： http://{0}:{1}/    {2}" -f $_.IPAddress, $FrontendPort, $_.InterfaceAlias) -ForegroundColor White }
}
Write-Host "  后端健康检查：   http://localhost:$BackendPort/api/v1/public/health" -ForegroundColor White
Write-Host ""
Write-Host "  演示账号（口令均为 Seed@12345）：" -ForegroundColor White
Write-Host "    seed_yufeng（屿风，与海盐互关）/ seed_haiyan（海盐）/ seed_linjian（林间）" -ForegroundColor Gray
Write-Host "  管理端账号：admin / Admin123456（登录页归包 6，暂未落盘）" -ForegroundColor Gray
Write-Host ""
Write-Host "  重新灌种子：powershell -ExecutionPolicy Bypass -File scripts\seed.ps1" -ForegroundColor Gray
Write-Host "  停止服务：  powershell -ExecutionPolicy Bypass -File scripts\demo-up.ps1 -Stop" -ForegroundColor Gray
