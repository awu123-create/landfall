#!/usr/bin/env bash
# Landfall（见屿）Sprint-1 确定性演示种子：一键重置并灌入账号、标签、作品、媒体与本地演示图。
#
# 用法（Git Bash / WSL / Linux / macOS）：
#   scripts/seed.sh                       # 重置后灌入，图片复制到 backend/uploads/images
#   scripts/seed.sh --storage-dir <目录>  # 自定义图片落位（需与 landfall.storage.local-path 一致）
#   scripts/seed.sh --no-reset            # 只补插，不清旧种子
#   scripts/seed.sh --via-docker          # 用 docker compose exec 里的 psql
#   scripts/seed.sh --dry-run             # 只检查依赖与文件，不连库
#   scripts/seed.sh --help
#
# 前置条件：
#   1. 已执行 V001（账号）与 V002（关注关系）：后端首次启动或 make up + backend-run 会自动执行；
#   2. 作品与媒体表由包 2 的 V003__post_init_tables.sql 提供（PR #44），未合入时步骤 2/3 显式报错；
#   3. psql 可执行，或本机 Docker 可用。
#
# 退出码：0 成功；1 依赖缺失；2 数据库操作失败；3 校验计数不符。

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

SEED_PREFIX="019ac1a0-5e00-7a00-8a00-"
RESET=1
DRY_RUN=0
VIA_DOCKER=0
IMAGE_DIR="${ROOT_DIR}/seed/images"
# 默认与 landfall.storage.local-path=./uploads 对齐；后端由 make backend-run 在 backend/ 目录启动。
STORAGE_DIR="${ROOT_DIR}/backend/uploads/images"
PSQL_BIN="${PSQL_BIN:-psql}"
DATABASE_URL="${DATABASE_URL:-postgresql://${POSTGRES_USER:-landfall}:${POSTGRES_PASSWORD:-landfall123}@${POSTGRES_HOST:-localhost}:${POSTGRES_PORT:-5432}/${POSTGRES_DB:-landfall}}"
COMPOSE_DB_SERVICE="${COMPOSE_DB_SERVICE:-postgres}"
COMPOSE_DB_USER="${POSTGRES_USER:-landfall}"
COMPOSE_DB_NAME="${POSTGRES_DB:-landfall}"

usage() {
    sed -n '2,24p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --reset) RESET=1 ;;
        --no-reset) RESET=0 ;;
        --dry-run) DRY_RUN=1 ;;
        --via-docker) VIA_DOCKER=1 ;;
        --image-dir) IMAGE_DIR="${2:?--image-dir 需要参数}"; shift ;;
        --storage-dir) STORAGE_DIR="${2:?--storage-dir 需要参数}"; shift ;;
        --database-url) DATABASE_URL="${2:?--database-url 需要参数}"; shift ;;
        --psql) PSQL_BIN="${2:?--psql 需要参数}"; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "未知参数：$1（--help 查看用法）" >&2; exit 1 ;;
    esac
    shift
done

log() { printf '[seed] %s\n' "$*"; }
fail() { printf '[seed] 错误：%s\n' "$*" >&2; exit "${2:-2}"; }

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
for required in 00_reset.sql 01_accounts.sql 02_posts.sql 03_media.sql; do
    [[ -f "${ROOT_DIR}/seed/${required}" ]] || fail "缺少 seed/${required}"
done
[[ -d "${IMAGE_DIR}" ]] || fail "缺少演示图目录：${IMAGE_DIR}（可运行 python seed/generate-images.py 生成）"

# ---------- 1. 重置 ----------
if [[ "${RESET}" -eq 1 ]]; then
    log "步骤 0/5：清理旧种子数据（固定 UUID 前缀 ${SEED_PREFIX}）"
    if [[ "${DRY_RUN}" -eq 0 ]]; then
        run_sql_file "${ROOT_DIR}/seed/00_reset.sql"
    fi
else
    log "跳过重置（--no-reset）"
fi

# ---------- 2. 账号 ----------
log "步骤 1/5：灌入 3 个演示账号、角色绑定、互关关系与活跃流水"
if [[ "${DRY_RUN}" -eq 0 ]]; then
    run_sql_file "${ROOT_DIR}/seed/01_accounts.sql"
fi

# ---------- 3. 作品 ----------
log "步骤 2/5：灌入 8 个标签、18 条作品与 24 条作品-标签关联"
if [[ "${DRY_RUN}" -eq 0 ]]; then
    if ! run_sql_file "${ROOT_DIR}/seed/02_posts.sql"; then
        fail "作品层灌入失败：请确认包 2 的 V003（PR #44）已合入且 posts 列与 V003 一致（post_type，无 cover/计数列）。"
    fi
fi

# ---------- 4. 媒体 ----------
log "步骤 3/5：灌入 14 条 media_assets（图片由 /api/v1/public/media/{assetId}/raw 读取）"
if [[ "${DRY_RUN}" -eq 0 ]]; then
    if ! run_sql_file "${ROOT_DIR}/seed/03_media.sql"; then
        fail "媒体层灌入失败：请确认包 2 的 V003（PR #44）已合入且 media_assets 列与 V003 一致。"
    fi
fi

# ---------- 5. 图片落位 ----------
if [[ "${DRY_RUN}" -eq 0 ]]; then
    log "步骤 4/5：复制演示图 -> ${STORAGE_DIR}"
    mkdir -p "${STORAGE_DIR}"
    cp -f "${IMAGE_DIR}"/*.jpg "${STORAGE_DIR}/"
    log "已复制 $(find "${STORAGE_DIR}" -maxdepth 1 -name '*.jpg' | wc -l | tr -d ' ') 张图片"
fi

# ---------- 6. 校验 ----------
if [[ "${DRY_RUN}" -eq 0 ]]; then
    status=0
    users="$(count_rows sys_user id)"
    follows="$(query_scalar "SELECT count(*) FROM user_follows WHERE follower_id::text LIKE '${SEED_PREFIX}%';")"
    [[ "${users}" == "3" ]] || { log "校验失败：sys_user 期望 3，实际 ${users}"; status=3; }
    [[ "${follows}" == "3" ]] || { log "校验失败：user_follows 期望 3，实际 ${follows}"; status=3; }

    if table_exists posts; then
        posts="$(count_rows posts id)"
        tags="$(count_rows tags id)"
        links="$(query_scalar "SELECT count(*) FROM post_tags WHERE post_id::text LIKE '${SEED_PREFIX}%';")"
        media="$(query_scalar "SELECT count(*) FROM media_assets WHERE post_id::text LIKE '${SEED_PREFIX}%';")"
        [[ "${posts}" == "18" ]] || { log "校验失败：posts 期望 18，实际 ${posts}"; status=3; }
        [[ "${tags}" == "8" ]] || { log "校验失败：tags 期望 8，实际 ${tags}"; status=3; }
        [[ "${links}" == "24" ]] || { log "校验失败：post_tags 期望 24，实际 ${links}"; status=3; }
        [[ "${media}" == "14" ]] || { log "校验失败：media_assets 期望 14，实际 ${media}"; status=3; }
        log "计数：账号=${users} 关注=${follows} 作品=${posts} 标签=${tags} 关联=${links} 媒体=${media}"
    else
        log "计数：账号=${users} 关注=${follows}；作品/媒体表尚未创建（等待 PR #44 的 V003），已跳过对应校验"
    fi

    [[ "${status}" -eq 0 ]] || exit "${status}"
fi

log "完成。演示账号：seed_yufeng / seed_haiyan / seed_linjian，口令 Seed@12345（仅本地演示）"  # pragma: allowlist secret
log "重置：scripts/seed.sh --reset ；快速冒烟：python tests/smoke/smoke.py"
