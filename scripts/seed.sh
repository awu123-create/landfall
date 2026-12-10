#!/usr/bin/env bash
# Landfall（见屿）Sprint-2 确定性演示种子：一键重置并灌入账号、标签、作品、多图/视频媒体与敏感词样本。
#
# 用法（Git Bash / WSL / Linux / macOS）：
#   scripts/seed.sh                       # 重置后灌入，图片/视频复制到 backend/uploads
#   scripts/seed.sh --storage-dir <目录>  # 自定义图片落位（需与 landfall.storage.local-path 一致）
#   scripts/seed.sh --video-storage-dir <目录>
#   scripts/seed.sh --no-reset            # 只补插，不清旧种子
#   scripts/seed.sh --via-docker          # 用 docker compose exec 里的 psql
#   scripts/seed.sh --strict              # 可选依赖缺失时判定失败（最终验收用）
#   scripts/seed.sh --dry-run             # 只检查依赖与文件，不连库
#   scripts/seed.sh --help
#
# 前置条件：
#   1. 已执行 V001–V004；V003 提供作品/媒体表，V004 提供敏感词表；
#   2. 评分/评论/点赞表尚未合入时，对应步骤打印 deferred，不阻断默认模式；
#   3. psql 可执行，或本机 Docker 可用。
#
# 退出码：0 成功；1 依赖缺失；2 数据库操作失败；3 计数/严格校验不符。

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

SEED_PREFIX="019ac1a0-5e00-7a00-8a00-"
RESET=1
DRY_RUN=0
VIA_DOCKER=0
STRICT=0
IMAGE_DIR="${ROOT_DIR}/seed/images"
VIDEO_DIR="${ROOT_DIR}/seed/videos"
# 默认与 landfall.storage.local-path=./uploads 对齐；后端由 make backend-run 在 backend/ 目录启动。
STORAGE_DIR="${ROOT_DIR}/backend/uploads/images"
VIDEO_STORAGE_DIR="${ROOT_DIR}/backend/uploads/videos"
PSQL_BIN="${PSQL_BIN:-psql}"
DATABASE_URL="${DATABASE_URL:-postgresql://${POSTGRES_USER:-landfall}:${POSTGRES_PASSWORD:-landfall123}@${POSTGRES_HOST:-localhost}:${POSTGRES_PORT:-5432}/${POSTGRES_DB:-landfall}}"
COMPOSE_DB_SERVICE="${COMPOSE_DB_SERVICE:-postgres}"
COMPOSE_DB_USER="${POSTGRES_USER:-landfall}"
COMPOSE_DB_NAME="${POSTGRES_DB:-landfall}"

usage() {
    sed -n '2,28p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --reset) RESET=1 ;;
        --no-reset) RESET=0 ;;
        --dry-run) DRY_RUN=1 ;;
        --via-docker) VIA_DOCKER=1 ;;
        --strict) STRICT=1 ;;
        --image-dir) IMAGE_DIR="${2:?--image-dir 需要参数}"; shift ;;
        --video-dir) VIDEO_DIR="${2:?--video-dir 需要参数}"; shift ;;
        --storage-dir) STORAGE_DIR="${2:?--storage-dir 需要参数}"; shift ;;
        --video-storage-dir) VIDEO_STORAGE_DIR="${2:?--video-storage-dir 需要参数}"; shift ;;
        --database-url) DATABASE_URL="${2:?--database-url 需要参数}"; shift ;;
        --psql) PSQL_BIN="${2:?--psql 需要参数}"; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "未知参数：$1（--help 查看用法）" >&2; exit 1 ;;
    esac
    shift
done

log() { printf '[seed] %s\n' "$*"; }
warn() { printf '[seed] deferred: %s\n' "$*" >&2; }
fail() { printf '[seed] 错误：%s\n' "$*" >&2; exit "${2:-2}"; }

EXPECTED_USERS=5
EXPECTED_FOLLOWS=3
EXPECTED_POSTS=20
EXPECTED_TAGS=10
EXPECTED_LINKS=28
EXPECTED_MEDIA=18

run_sql() {
    if [[ "${VIA_DOCKER}" -eq 1 ]]; then
        docker compose -f "${ROOT_DIR}/docker-compose.yml" exec -T -e PGCLIENTENCODING=UTF8 "${COMPOSE_DB_SERVICE}" \
            psql -v ON_ERROR_STOP=1 -U "${COMPOSE_DB_USER}" -d "${COMPOSE_DB_NAME}" "$@"
    else
        PGCLIENTENCODING=UTF8 "${PSQL_BIN}" -v ON_ERROR_STOP=1 "${DATABASE_URL}" "$@"
    fi
}

run_sql_file() {
    local path="$1"
    if [[ "${VIA_DOCKER}" -eq 1 ]]; then
        # 容器内看不到宿主机路径，必须把文件内容通过 stdin 送进去（-f - 表示读 stdin）
        docker compose -f "${ROOT_DIR}/docker-compose.yml" exec -T -e PGCLIENTENCODING=UTF8 "${COMPOSE_DB_SERVICE}" \
            psql -v ON_ERROR_STOP=1 -f - -U "${COMPOSE_DB_USER}" -d "${COMPOSE_DB_NAME}" <"${path}"
    else
        PGCLIENTENCODING=UTF8 "${PSQL_BIN}" -v ON_ERROR_STOP=1 "${DATABASE_URL}" -f "${path}"
    fi
}

query_scalar() {
    if [[ "${VIA_DOCKER}" -eq 1 ]]; then
        docker compose -f "${ROOT_DIR}/docker-compose.yml" exec -T -e PGCLIENTENCODING=UTF8 "${COMPOSE_DB_SERVICE}" \
            psql -At -U "${COMPOSE_DB_USER}" -d "${COMPOSE_DB_NAME}" -c "$1"
    else
        PGCLIENTENCODING=UTF8 "${PSQL_BIN}" -At "${DATABASE_URL}" -c "$1"
    fi
}

table_exists() {
    [[ "$(query_scalar "SELECT to_regclass('public.$1') IS NOT NULL;")" == "t" ]]
}

count_rows() {
    query_scalar "SELECT count(*) FROM $1 WHERE $2::text LIKE '${SEED_PREFIX}%';"
}

# ---------- 0. 依赖检查 ----------
if [[ "${DRY_RUN}" -eq 1 ]]; then
    log "dry-run：跳过数据库检查"
else
    if [[ "${VIA_DOCKER}" -eq 0 ]] && ! command -v "${PSQL_BIN}" >/dev/null 2>&1; then
        fail "找不到 ${PSQL_BIN}。请安装 PostgreSQL 客户端，或改用 --via-docker。"
    fi
    if [[ "${VIA_DOCKER}" -eq 1 ]] && ! command -v docker >/dev/null 2>&1; then
        fail "找不到 docker 命令，无法使用 --via-docker。"
    fi
    if ! query_scalar "SELECT 1;" >/dev/null 2>&1; then
        fail "无法连接数据库：${DATABASE_URL}。请先执行 make up 并确认容器健康。"
    fi
fi
for required in 00_reset.sql 01_accounts.sql 02_posts.sql 03_media.sql 05_moderation.sql; do
    [[ -f "${ROOT_DIR}/seed/${required}" ]] || fail "缺少 seed/${required}"
done
[[ -d "${IMAGE_DIR}" ]] || fail "缺少演示图目录：${IMAGE_DIR}（可运行 python seed/generate-images.py 生成）"

VIDEO_FILES=()
if [[ -d "${VIDEO_DIR}" ]]; then
    for file in "${VIDEO_DIR}"/*.mp4; do
        [[ -e "${file}" ]] || continue
        VIDEO_FILES+=("${file}")
    done
fi
if [[ "${#VIDEO_FILES[@]}" -eq 0 ]]; then
    warn "未找到 seed/videos/*.mp4；视频作品可写入数据库，但播放验收会 deferred（安装 ffmpeg 后运行 seed/generate-video.py）"
    [[ "${STRICT}" -eq 0 ]] || fail "严格模式要求至少 1 个视频样片：${VIDEO_DIR}" 3
fi

# ---------- 1. 重置 ----------
if [[ "${RESET}" -eq 1 ]]; then
    log "步骤 0/6：清理旧种子数据（固定 UUID 前缀 ${SEED_PREFIX}）"
    if [[ "${DRY_RUN}" -eq 0 ]]; then
        run_sql_file "${ROOT_DIR}/seed/00_reset.sql"
    fi
else
    log "跳过重置（--no-reset）"
fi

# ---------- 2. 账号 ----------
log "步骤 1/6：灌入 5 个演示账号（含审核员/冒烟账号）、角色绑定、互关关系与活跃流水"
if [[ "${DRY_RUN}" -eq 0 ]]; then
    run_sql_file "${ROOT_DIR}/seed/01_accounts.sql"
fi

# ---------- 3. 作品 ----------
log "步骤 2/6：灌入 10 个标签、20 条作品（含多图/短视频）与 28 条作品-标签关联"
if [[ "${DRY_RUN}" -eq 0 ]]; then
    if ! run_sql_file "${ROOT_DIR}/seed/02_posts.sql"; then
        fail "作品层灌入失败：请确认 V003 已合入且 posts 列与 V003 一致。"
    fi
fi

# ---------- 4. 媒体 ----------
log "步骤 3/6：灌入 18 条 media_assets（多图 + 短视频）"
if [[ "${DRY_RUN}" -eq 0 ]]; then
    if ! run_sql_file "${ROOT_DIR}/seed/03_media.sql"; then
        fail "媒体层灌入失败：请确认 V003 已合入且 media_assets 列与 V003 一致。"
    fi
fi

# ---------- 5. 敏感词 ----------
log "步骤 4/6：灌入敏感词样本"
if [[ "${DRY_RUN}" -eq 0 ]]; then
    run_sql_file "${ROOT_DIR}/seed/05_moderation.sql"
fi

# ---------- 6. 图片/视频落位 ----------
if [[ "${DRY_RUN}" -eq 0 ]]; then
    log "步骤 5/6：复制演示图 -> ${STORAGE_DIR}"
    mkdir -p "${STORAGE_DIR}"
    cp -f "${IMAGE_DIR}"/*.jpg "${STORAGE_DIR}/"
    log "已复制 $(find "${STORAGE_DIR}" -maxdepth 1 -name '*.jpg' | wc -l | tr -d ' ') 张图片"
    if [[ "${#VIDEO_FILES[@]}" -gt 0 ]]; then
        log "复制演示视频 -> ${VIDEO_STORAGE_DIR}"
        mkdir -p "${VIDEO_STORAGE_DIR}"
        cp -f "${VIDEO_DIR}"/*.mp4 "${VIDEO_STORAGE_DIR}/"
        log "已复制 $(find "${VIDEO_STORAGE_DIR}" -maxdepth 1 -name '*.mp4' | wc -l | tr -d ' ') 个视频"
    fi
fi

# ---------- 7. 校验 ----------
if [[ "${DRY_RUN}" -eq 0 ]]; then
    status=0
    users="$(count_rows sys_user id)"
    follows="$(query_scalar "SELECT count(*) FROM user_follows WHERE follower_id::text LIKE '${SEED_PREFIX}%';")"
    [[ "${users}" == "${EXPECTED_USERS}" ]] || { log "校验失败：sys_user 期望 ${EXPECTED_USERS}，实际 ${users}"; status=3; }
    [[ "${follows}" == "${EXPECTED_FOLLOWS}" ]] || { log "校验失败：user_follows 期望 ${EXPECTED_FOLLOWS}，实际 ${follows}"; status=3; }

    if table_exists posts; then
        posts="$(count_rows posts id)"
        tags="$(count_rows tags id)"
        links="$(query_scalar "SELECT count(*) FROM post_tags WHERE post_id::text LIKE '${SEED_PREFIX}%';")"
        media="$(query_scalar "SELECT count(*) FROM media_assets WHERE post_id::text LIKE '${SEED_PREFIX}%';")"
        [[ "${posts}" == "${EXPECTED_POSTS}" ]] || { log "校验失败：posts 期望 ${EXPECTED_POSTS}，实际 ${posts}"; status=3; }
        [[ "${tags}" == "${EXPECTED_TAGS}" ]] || { log "校验失败：tags 期望 ${EXPECTED_TAGS}，实际 ${tags}"; status=3; }
        [[ "${links}" == "${EXPECTED_LINKS}" ]] || { log "校验失败：post_tags 期望 ${EXPECTED_LINKS}，实际 ${links}"; status=3; }
        [[ "${media}" == "${EXPECTED_MEDIA}" ]] || { log "校验失败：media_assets 期望 ${EXPECTED_MEDIA}，实际 ${media}"; status=3; }
        log "基础计数：账号=${users} 关注=${follows} 作品=${posts} 标签=${tags} 关联=${links} 媒体=${media}"
    else
        log "基础计数：账号=${users} 关注=${follows}；作品/媒体表尚未创建（等待 V003），已跳过对应校验"
    fi

    check_optional() {
        local table="$1" label="$2" expected="$3" sql="$4"
        if table_exists "${table}"; then
            actual="$(query_scalar "${sql}")"
            if [[ "${actual}" == "${expected}" ]]; then
                log "${label}样本：${actual} 条"
            else
                log "校验失败：${label} 期望 ${expected}，实际 ${actual}"
                status=3
            fi
        else
            warn "${label}表尚未合入（等待对应迁移），跳过校验"
            [[ "${STRICT}" -eq 0 ]] || status=3
        fi
    }

    check_optional sensitive_words "敏感词" 3 "SELECT count(*) FROM sensitive_words WHERE id::text LIKE '${SEED_PREFIX}%';"

    [[ "${status}" -eq 0 ]] || exit "${status}"
fi

log "完成。演示账号：seed_yufeng / seed_haiyan / seed_linjian / seed_moderator / seed_smoke，口令 Seed@12345（仅本地演示）"  # pragma: allowlist secret
log "重置：scripts/seed.sh --reset ；快速冒烟：python tests/smoke/smoke.py"
