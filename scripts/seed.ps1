<#
.SYNOPSIS
    Landfall（见屿）Sprint-2 确定性演示种子：一键重置并灌入账号、标签、作品、多图/视频媒体与敏感词样本。

.DESCRIPTION
    与 scripts/seed.sh 语义一致，供没有 Git Bash / WSL 的 Windows 环境使用。
    执行顺序：
      00_reset.sql -> 01_accounts.sql -> 02_posts.sql -> 03_media.sql
      -> 05_moderation.sql -> 复制图片/视频 -> 计数校验。

    默认模式允许“依赖未合入”的可选表缺失（打印 deferred）；-Strict 模式下缺失即失败，
    用于依赖全部合入后的最终验收。

    前置条件：
      1. 已执行 V001–V004；V003 提供作品/媒体表，V004 提供敏感词表；
      2. 评分/评论/点赞表尚未合入时，对应 steps 打印 deferred，不阻断默认模式；
      3. psql 可执行，或本机 Docker 可用（-ViaDocker）。

.EXAMPLE
    pwsh -File scripts/seed.ps1
    pwsh -File scripts/seed.ps1 -StorageDir D:\landfall\backend\uploads\images
    pwsh -File scripts/seed.ps1 -NoReset
    pwsh -File scripts/seed.ps1 -ViaDocker
    pwsh -File scripts/seed.ps1 -Strict
    pwsh -File scripts/seed.ps1 -DryRun

.NOTES
    退出码：0 成功；1 依赖缺失；2 数据库操作失败；3 计数/严格校验不符。
#>
[CmdletBinding()]
param(
    [switch]$NoReset,
    [switch]$ViaDocker,
    [switch]$DryRun,
    [switch]$Strict,
    [string]$ImageDir = "",
    [string]$VideoDir = "",
    [string]$StorageDir = "",
    [string]$VideoStorageDir = "",
    [string]$DatabaseUrl = "",
    [string]$PsqlPath = "psql",
    [string]$ComposeDbService = "postgres"
)

$ErrorActionPreference = "Stop"
$SeedPrefix = "019ac1a0-5e00-7a00-8a00-"
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
if ([string]::IsNullOrWhiteSpace($ImageDir)) { $ImageDir = Join-Path $RepoRoot "seed\images" }
if ([string]::IsNullOrWhiteSpace($VideoDir)) { $VideoDir = Join-Path $RepoRoot "seed\videos" }
# 默认与 landfall.storage.local-path=./uploads 对齐；后端由 make backend-run 在 backend/ 目录启动。
if ([string]::IsNullOrWhiteSpace($StorageDir)) { $StorageDir = Join-Path $RepoRoot "backend\uploads\images" }
if ([string]::IsNullOrWhiteSpace($VideoStorageDir)) { $VideoStorageDir = Join-Path $RepoRoot "backend\uploads\videos" }
if ([string]::IsNullOrWhiteSpace($DatabaseUrl)) {
    $pgUser = if ($env:POSTGRES_USER) { $env:POSTGRES_USER } else { "landfall" }
    $pgPassword = if ($env:POSTGRES_PASSWORD) { $env:POSTGRES_PASSWORD } else { "landfall123" }
    $pgHost = if ($env:POSTGRES_HOST) { $env:POSTGRES_HOST } else { "localhost" }
    $pgPort = if ($env:POSTGRES_PORT) { $env:POSTGRES_PORT } else { "5432" }
    $pgDb = if ($env:POSTGRES_DB) { $env:POSTGRES_DB } else { "landfall" }
    $DatabaseUrl = "postgresql://${pgUser}:${pgPassword}@${pgHost}:${pgPort}/${pgDb}"
}
$ComposeUser = if ($env:POSTGRES_USER) { $env:POSTGRES_USER } else { "landfall" }
$ComposeDb = if ($env:POSTGRES_DB) { $env:POSTGRES_DB } else { "landfall" }
$env:PGCLIENTENCODING = "UTF8"
# Windows PowerShell 5.1 默认用 ASCII 管道给原生命令，中文注释会被破坏；显式改为 UTF-8（无 BOM）。
$OutputEncoding = New-Object System.Text.UTF8Encoding($false)

$Expected = [ordered]@{
    users   = 5
    follows = 3
    posts   = 20
    tags    = 10
    links   = 28
    media   = 18
}
$OptionalExpectations = @(
    @{ Table = "sensitive_words"; Label = "敏感词"; Count = 3; Sql = "SELECT count(*) FROM sensitive_words WHERE id::text LIKE '${SeedPrefix}%';" }
)

function Write-Log([string]$Message) { Write-Host "[seed] $Message" }
function Write-Warn([string]$Message) { Write-Host "[seed] deferred: $Message" -ForegroundColor Yellow }
function Write-Fail([string]$Message, [int]$Code = 2) {
    [Console]::Error.WriteLine("[seed] 错误：$Message")
    exit $Code
}

function Invoke-Psql {
    param([string[]]$PsqlArgs)
    if ($ViaDocker) {
        $composeFile = Join-Path $RepoRoot "docker-compose.yml"
        & docker compose -f $composeFile exec -T $ComposeDbService psql -v ON_ERROR_STOP=1 -U $ComposeUser -d $ComposeDb @PsqlArgs
    }
    else {
        & $PsqlPath -v ON_ERROR_STOP=1 $DatabaseUrl @PsqlArgs
    }
    if ($LASTEXITCODE -ne 0) { Write-Fail "psql 执行失败（退出码 $LASTEXITCODE）" }
}

function Invoke-Scalar([string]$Sql) {
    if ($ViaDocker) {
        $composeFile = Join-Path $RepoRoot "docker-compose.yml"
        $value = & docker compose -f $composeFile exec -T $ComposeDbService psql -At -U $ComposeUser -d $ComposeDb -c $Sql
    }
    else {
        $value = & $PsqlPath -At $DatabaseUrl -c $Sql
    }
    if ($LASTEXITCODE -ne 0) { Write-Fail "查询失败：$Sql" }
    return ($value | Out-String).Trim()
}

function Test-Table([string]$Table) {
    return (Invoke-Scalar "SELECT to_regclass('public.$Table') IS NOT NULL;") -eq "t"
}

function Invoke-RunFile([string]$Path) {
    if ($ViaDocker) {
        # 容器内看不到宿主机路径，必须把文件内容通过 stdin 管道送进去（-f - 表示读 stdin）
        $composeFile = Join-Path $RepoRoot "docker-compose.yml"
        Get-Content -LiteralPath $Path -Raw -Encoding utf8 |
            & docker compose -f $composeFile exec -T -e PGCLIENTENCODING=UTF8 $ComposeDbService `
                psql -v ON_ERROR_STOP=1 -f - -U $ComposeUser -d $ComposeDb
        if ($LASTEXITCODE -ne 0) { Write-Fail "psql 执行失败（退出码 $LASTEXITCODE）：$Path" }
    }
    else {
        Invoke-Psql @("-f", $Path)
    }
}

if ($DryRun) {
    Write-Log "dry-run：跳过数据库检查"
}
else {
    if (-not $ViaDocker -and -not (Get-Command $PsqlPath -ErrorAction SilentlyContinue)) {
        Write-Fail "找不到 $PsqlPath。请安装 PostgreSQL 客户端，或改用 -ViaDocker。" 1
    }
    if ($ViaDocker -and -not (Get-Command docker -ErrorAction SilentlyContinue)) {
        Write-Fail "找不到 docker 命令，无法使用 -ViaDocker。" 1
    }
    $probe = Invoke-Scalar "SELECT 1;"
    if ($probe -ne "1") { Write-Fail "无法连接数据库：$DatabaseUrl。请先执行 make up 并确认容器健康。" 1 }
}

$requiredFiles = @(
    "seed\00_reset.sql", "seed\01_accounts.sql", "seed\02_posts.sql", "seed\03_media.sql",
    "seed\05_moderation.sql"
)
foreach ($required in $requiredFiles) {
    if (-not (Test-Path (Join-Path $RepoRoot $required))) { Write-Fail "缺少 $required" 1 }
}
if (-not (Test-Path $ImageDir)) { Write-Fail "缺少演示图目录：$ImageDir（可运行 python seed/generate-images.py 生成）" 1 }
$videoFiles = @()
if (Test-Path $VideoDir) { $videoFiles = @(Get-ChildItem -LiteralPath $VideoDir -Filter "*.mp4" -File) }
if ($videoFiles.Count -eq 0) {
    Write-Warn "未找到 seed/videos/*.mp4；视频作品可写入数据库，但播放验收会 deferred（安装 ffmpeg 后运行 seed/generate-video.py）"
    if ($Strict) { Write-Fail "严格模式要求至少 1 个视频样片：$VideoDir" 3 }
}

try {
    if (-not $NoReset) {
        Write-Log "步骤 0/6：清理旧种子数据（固定 UUID 前缀 $SeedPrefix）"
        if (-not $DryRun) { Invoke-RunFile (Join-Path $RepoRoot "seed\00_reset.sql") }
    }
    else {
        Write-Log "跳过重置（-NoReset）"
    }

    Write-Log "步骤 1/6：灌入 5 个演示账号（含审核员/冒烟账号）、角色绑定、互关关系与活跃流水"
    if (-not $DryRun) { Invoke-RunFile (Join-Path $RepoRoot "seed\01_accounts.sql") }

    Write-Log "步骤 2/6：灌入 10 个标签、20 条作品（含多图/短视频）与 28 条作品-标签关联"
    if (-not $DryRun) { Invoke-RunFile (Join-Path $RepoRoot "seed\02_posts.sql") }

    Write-Log "步骤 3/6：灌入 18 条 media_assets（多图 + 短视频；图片由 /api/v1/public/media/{assetId}/raw 读取）"
    if (-not $DryRun) { Invoke-RunFile (Join-Path $RepoRoot "seed\03_media.sql") }

    Write-Log "步骤 4/6：灌入敏感词样本"
    if (-not $DryRun) { Invoke-RunFile (Join-Path $RepoRoot "seed\05_moderation.sql") }

    if (-not $DryRun) {
        Write-Log "步骤 5/6：复制演示图 -> $StorageDir"
        New-Item -ItemType Directory -Force -Path $StorageDir | Out-Null
        Copy-Item -Path (Join-Path $ImageDir "*.jpg") -Destination $StorageDir -Force
        $copied = (Get-ChildItem -LiteralPath $StorageDir -Filter "*.jpg" | Measure-Object).Count
        Write-Log "已复制 $copied 张图片"

        if ($videoFiles.Count -gt 0) {
            Write-Log "复制演示视频 -> $VideoStorageDir"
            New-Item -ItemType Directory -Force -Path $VideoStorageDir | Out-Null
            $videoFiles | ForEach-Object { Copy-Item -LiteralPath $_.FullName -Destination $VideoStorageDir -Force }
            Write-Log "已复制 $($videoFiles.Count) 个视频"
        }
    }

    if (-not $DryRun) {
        $status = 0
        $users = Invoke-Scalar "SELECT count(*) FROM sys_user WHERE id::text LIKE '${SeedPrefix}%';"
        $follows = Invoke-Scalar "SELECT count(*) FROM user_follows WHERE follower_id::text LIKE '${SeedPrefix}%';"
        if ($users -ne "$($Expected.users)") { Write-Log "校验失败：sys_user 期望 $($Expected.users)，实际 $users"; $status = 3 }
        if ($follows -ne "$($Expected.follows)") { Write-Log "校验失败：user_follows 期望 $($Expected.follows)，实际 $follows"; $status = 3 }

        if (Test-Table "posts") {
            $posts = Invoke-Scalar "SELECT count(*) FROM posts WHERE id::text LIKE '${SeedPrefix}%';"
            $tags = Invoke-Scalar "SELECT count(*) FROM tags WHERE id::text LIKE '${SeedPrefix}%';"
            $links = Invoke-Scalar "SELECT count(*) FROM post_tags WHERE post_id::text LIKE '${SeedPrefix}%';"
            $media = Invoke-Scalar "SELECT count(*) FROM media_assets WHERE post_id::text LIKE '${SeedPrefix}%';"
            if ($posts -ne "$($Expected.posts)") { Write-Log "校验失败：posts 期望 $($Expected.posts)，实际 $posts"; $status = 3 }
            if ($tags -ne "$($Expected.tags)") { Write-Log "校验失败：tags 期望 $($Expected.tags)，实际 $tags"; $status = 3 }
            if ($links -ne "$($Expected.links)") { Write-Log "校验失败：post_tags 期望 $($Expected.links)，实际 $links"; $status = 3 }
            if ($media -ne "$($Expected.media)") { Write-Log "校验失败：media_assets 期望 $($Expected.media)，实际 $media"; $status = 3 }
            Write-Log "基础计数：账号=$users 关注=$follows 作品=$posts 标签=$tags 关联=$links 媒体=$media"
        }
        else {
            Write-Log "基础计数：账号=$users 关注=$follows；作品/媒体表尚未创建（等待 V003），已跳过对应校验"
        }

        foreach ($item in $OptionalExpectations) {
            if (Test-Table $item.Table) {
                $actual = Invoke-Scalar $item.Sql
                if ($actual -ne "$($item.Count)") {
                    Write-Log "校验失败：$($item.Label) 期望 $($item.Count)，实际 $actual"
                    $status = 3
                }
                else {
                    Write-Log "$($item.Label)样本：$actual 条"
                }
            }
            else {
                Write-Warn "$($item.Label)表尚未合入（等待对应迁移），跳过校验"
                if ($Strict) { $status = 3 }
            }
        }

        if ($status -ne 0) { exit $status }
    }
}
finally {
}

Write-Log "完成。演示账号：seed_yufeng / seed_haiyan / seed_linjian / seed_moderator / seed_smoke，口令 Seed@12345（仅本地演示）"  # pragma: allowlist secret
Write-Log "重置：pwsh -File scripts/seed.ps1 ；快速冒烟：python tests/smoke/smoke.py"
