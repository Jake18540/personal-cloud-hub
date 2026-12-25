#!/bin/bash
set -euo pipefail
umask 077

BACKUP_DIR="${BACKUP_DIR:-/data/backups/database}"
TMP_DIR="${TMP_DIR:-${BACKUP_DIR}/.tmp}"
DOCKER_BIN="${DOCKER_BIN:-docker}"
PYTHON_BIN="${PYTHON_BIN:-python3}"
MARIADB_CONTAINER="${MARIADB_CONTAINER:-1Panel-mariadb-o6M2}"
MEMOS_DB="${MEMOS_DB:-/opt/1panel/apps/local/memos/data/memos_prod.db}"
AIGATEWAY_DB="${AIGATEWAY_DB:-/opt/1panel/apps/ai-gateway/ai-gateway/data/db/ai-gateway.db}"
KUMA_DB="${KUMA_DB:-/opt/1panel/apps/uptime-kuma/uptime-kuma/data/kuma.db}"
VANBLOG_DB="${VANBLOG_DB:-/data/apps/vanblog/data/vanblog.db}"
VANBLOG_TENANTS_DIR="${VANBLOG_TENANTS_DIR:-/data/apps}"
MAGPIE_PARENT="${MAGPIE_PARENT:-/opt/1panel/apps/local/magpie}"
VAULTWARDEN_DIR="${VAULTWARDEN_DIR:-/data/vaultwarden}"
SYNC_OFFSITE_SCRIPT="${SYNC_OFFSITE_SCRIPT:-/usr/local/bin/sync_offsite_backup.py}"
MIN_BACKUP_BYTES="${MIN_BACKUP_BYTES:-1024}"

mkdir -p "$BACKUP_DIR" "$TMP_DIR"

LOCK_FILE="${BACKUP_DIR}/.daily_backup.lock"
if command -v flock >/dev/null 2>&1; then
    exec 9>"$LOCK_FILE"
    if ! flock -n 9; then
        echo "[WARN] Another daily_backup.sh instance is already running; skipping." >&2
        exit 0
    fi
fi

cleanup_tmp() {
    rm -f "$BACKUP_DIR"/*.tmp "$TMP_DIR"/*.db 2>/dev/null || true
}
trap cleanup_tmp EXIT

DATE=$(date +%Y%m%d_%H%M%S)

verify_gzip_size() {
    local candidate="$1"
    local label="$2"
    gzip -t "$candidate"
    local size
    size=$(stat -c%s "$candidate")
    if [ "$size" -lt "$MIN_BACKUP_BYTES" ]; then
        echo "[ERROR] $label archive size too small (${size}B < ${MIN_BACKUP_BYTES}B)" >&2
        rm -f "$candidate"
        return 1
    fi
}

dump_mariadb() {
    local db="$1"
    local final_file="$2"
    local tmp_file="${final_file}.tmp"
    rm -f "$tmp_file"

    "$DOCKER_BIN" exec "$MARIADB_CONTAINER" sh -c 'set -e; mariadb-dump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction --quick "$1"' _ "$db" \
        | gzip -c > "$tmp_file"

    verify_gzip_size "$tmp_file" "$db"

    if ! zcat "$tmp_file" | tail -n 5 | grep -q "Dump completed"; then
        echo "[ERROR] $db dump missing 'Dump completed' completion marker" >&2
        rm -f "$tmp_file"
        return 1
    fi

    mv -f "$tmp_file" "$final_file"
}

backup_sqlite() {
    local src_db="$1"
    local final_file="$2"
    local prefix="$3"
    if [ ! -f "$src_db" ]; then
        return 0
    fi
    local tmp_raw="${TMP_DIR}/${prefix}_${DATE}.db"
    local tmp_gz="${final_file}.tmp"
    rm -f "$tmp_raw" "$tmp_gz"

    "$PYTHON_BIN" - "$src_db" "$tmp_raw" <<'PY'
import sqlite3
import sys

src_path, dst_path = sys.argv[1], sys.argv[2]
src = sqlite3.connect(src_path, timeout=30.0)
bkp = sqlite3.connect(dst_path, timeout=30.0)
try:
    src.backup(bkp)
finally:
    bkp.close()
    src.close()
PY

    gzip -c "$tmp_raw" > "$tmp_gz"
    rm -f "$tmp_raw"

    verify_gzip_size "$tmp_gz" "$prefix"
    mv -f "$tmp_gz" "$final_file"
}

backup_tar_gz() {
    local parent_dir="$1"
    local final_file="$2"
    local label="$3"
    shift 3
    local tmp_gz="${final_file}.tmp"
    rm -f "$tmp_gz"

    tar -czf "$tmp_gz" -C "$parent_dir" "$@"
    verify_gzip_size "$tmp_gz" "$label"
    if ! tar -tzf "$tmp_gz" >/dev/null 2>&1; then
        echo "[ERROR] $label tar archive verification failed" >&2
        rm -f "$tmp_gz"
        return 1
    fi
    mv -f "$tmp_gz" "$final_file"
}

# 1. 备份 Halo 博客数据库 (MariaDB)
dump_mariadb "halo_mew38c" "$BACKUP_DIR/halo_backup_${DATE}.sql.gz"

# 2. 备份 Vikunja 待办数据库 (MariaDB)
dump_mariadb "vikunja" "$BACKUP_DIR/vikunja_backup_${DATE}.sql.gz"

# 3. 备份 Memos 日记数据库 (SQLite 在线热备份)
backup_sqlite "$MEMOS_DB" "$BACKUP_DIR/memos_backup_${DATE}.db.gz" "memos_backup"

# 4. 备份 AI Gateway 数据库 (SQLite 在线热备份)
backup_sqlite "$AIGATEWAY_DB" "$BACKUP_DIR/aigateway_backup_${DATE}.db.gz" "aigateway_backup"

# 5. 备份 Uptime Kuma 监控数据库 (SQLite 在线热备份)
backup_sqlite "$KUMA_DB" "$BACKUP_DIR/kuma_backup_${DATE}.db.gz" "kuma_backup"

# 6. 备份 Magpie 模型网关配置与数据
if [ -d "${MAGPIE_PARENT}/config" ]; then
    backup_tar_gz "$MAGPIE_PARENT" "$BACKUP_DIR/magpie_backup_${DATE}.tar.gz" "magpie" config
fi

# 7. 备份 Vaultwarden 密码库数据库 (SQLite 在线热备份) 与配置
if [ -f "${VAULTWARDEN_DIR}/db.sqlite3" ]; then
    backup_sqlite "${VAULTWARDEN_DIR}/db.sqlite3" "$BACKUP_DIR/vaultwarden_backup_${DATE}.db.gz" "vaultwarden_backup"
    if [ -f "${VAULTWARDEN_DIR}/rsa_key.pem" ] && [ -f "${VAULTWARDEN_DIR}/rsa_key.pub.pem" ]; then
        backup_tar_gz "$VAULTWARDEN_DIR" "$BACKUP_DIR/vaultwarden_keys_${DATE}.tar.gz" "vaultwarden_keys" rsa_key.pem rsa_key.pub.pem
    fi
fi

# 8. 备份 VanBlog 博客数据库 (SQLite WAL 在线热备份)
backup_sqlite "$VANBLOG_DB" "$BACKUP_DIR/vanblog_backup_${DATE}.db.gz" "vanblog_backup"

# 8b. 动态备份所有多租户 VanBlog SQLite 数据库 (#124)
if [ -d "$VANBLOG_TENANTS_DIR" ]; then
    for tenant_db in "$VANBLOG_TENANTS_DIR"/vanblog-*/data/vanblog.db; do
        if [ -f "$tenant_db" ]; then
            tenant_dir=$(basename "$(dirname "$(dirname "$tenant_db")")")
            tenant_user="${tenant_dir#vanblog-}"
            if [[ "$tenant_user" =~ ^[A-Za-z0-9._-]+$ ]]; then
                backup_sqlite "$tenant_db" "$BACKUP_DIR/vanblog_tenant_${tenant_user}_backup_${DATE}.db.gz" "vanblog_tenant_${tenant_user}_backup"
            else
                echo "[WARN] Skip unsafe tenant directory name: $tenant_dir" >&2
            fi
        fi
    done
fi

# 9. 自动保留最近 14 天的本地备份，清理过期历史备份
find "$BACKUP_DIR" -maxdepth 1 -type f \( -name "*.sql.gz" -o -name "*.db.gz" -o -name "*.tar.gz" \) -mtime +14 -delete

# 10. 异地冷备同步与状态遥测记录（脚本缺失或同步失败均显式暴露非零退出码）
if [ ! -f "$SYNC_OFFSITE_SCRIPT" ]; then
    echo "❌ Offsite sync script missing: $SYNC_OFFSITE_SCRIPT" >&2
    exit 1
fi
OFFSITE_ARGS=()
if [ "${OFFSITE_FAIL_SOFT:-0}" = "1" ]; then
    OFFSITE_ARGS+=(--fail-soft)
fi
OFFSITE_RC=0
"$PYTHON_BIN" "$SYNC_OFFSITE_SCRIPT" "${OFFSITE_ARGS[@]}" || OFFSITE_RC=$?
if [ "$OFFSITE_RC" -ne 0 ]; then
    echo "❌ Offsite sync failed with exit code ${OFFSITE_RC}" >&2
    exit "$OFFSITE_RC"
fi
