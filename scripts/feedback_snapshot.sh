#!/usr/bin/env bash
# ==============================================================================
# scripts/feedback_snapshot.sh
# 定时拉取全量公开问题反馈并原子更新静态快照文件 /app/feedback.json
# 解决 B2/W2/W3 缺陷：
# - 遍历游标分页直到末尾 (B2)
# - 请求超时放宽至 60s (W2)
# - 门禁采用真实 ID 集合对比，支持 --force 覆盖并保留 .bak 副本 (W3)
# ==============================================================================
set -euo pipefail

OUT="${FEEDBACK_SNAPSHOT_OUT:-/opt/1panel/apps/openresty/openresty/root/app/feedback.json}"
LOCK="${OUT}.lock"

mkdir -p "$(dirname "$OUT")"

exec 9>"$LOCK"
if ! flock -n 9; then
    echo "[SKIP] 上一轮反馈快照抓取仍在运行，跳过本次并发执行 ($LOCK)"
    exit 0
fi

python3 - "$OUT" "$@" << 'EOF'
import sys
import os
import json
import ssl
import shutil
import tempfile
import urllib.request
import urllib.parse
from datetime import datetime, timezone

out_file = sys.argv[1]
cli_args = sys.argv[2:]

force_mode = ("--force" in cli_args) or (os.getenv("SNAPSHOT_FORCE") == "1") or (os.getenv("FEEDBACK_SNAPSHOT_ALLOW_DELETION") == "1")

def parse_iso_dt(value):
    if not value or not isinstance(value, str):
        return None
    try:
        dt = datetime.fromisoformat(value.replace("Z", "+00:00"))
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt.astimezone(timezone.utc)
    except Exception:
        return None

# 1. 读取既有快照基线（若存在，损坏时除非显式 --force 否则硬失败防放行残缺覆盖）
prev_count = 0
prev_ids = set()
if os.path.exists(out_file):
    try:
        with open(out_file, "r", encoding="utf-8") as f:
            prev_data = json.load(f)
        prev_items = prev_data.get("items")
        if not isinstance(prev_items, list):
            raise ValueError("items 字段缺失或非数组")
        prev_count = len(prev_items)
        prev_ids = {item.get("id") for item in prev_items if isinstance(item, dict) and item.get("id")}
    except Exception as e:
        if not force_mode:
            print(f"[FATAL] 既有快照文件解析失败，拒绝无基线覆盖 ({out_file}): {e}")
            print("[FATAL] 请人工核查或恢复 .bak，若确认覆盖请携带 --force 或 SNAPSHOT_FORCE=1")
            sys.exit(4)
        print(f"[WARN] 强制模式下忽略损坏的既有快照 ({out_file}): {e}")

# 2. 循环遍历游标抓取全量反馈
base_url = os.getenv("FEEDBACK_SNAPSHOT_URL", "https://127.0.0.1/api/public/feedback")
parsed_base = urllib.parse.urlsplit(base_url)
is_loopback = parsed_base.hostname in ("127.0.0.1", "::1", "localhost")
ctx = ssl.create_default_context()
if is_loopback and os.getenv("FEEDBACK_SNAPSHOT_INSECURE_LOCAL", "0") == "1":
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE

cursor = None
seen_cursors = set()
all_items = []
seen_ids = set()
latest_updated = "1970-01-01T00:00:00Z"
latest_updated_dt = parse_iso_dt(latest_updated)
page_round = 0
max_pages = 50
reached_end = False

while page_round < max_pages:
    page_round += 1
    params = {"limit": "100"}
    if cursor:
        params["cursor"] = cursor
    
    url = f"{base_url}?{urllib.parse.urlencode(params)}"
    req = urllib.request.Request(url, headers={"Host": "example.com"})
    data = None
    last_err = None
    for attempt in range(3):
        try:
            with urllib.request.urlopen(req, context=ctx, timeout=60) as resp:
                data = json.loads(resp.read().decode("utf-8"))
            break
        except Exception as e:
            last_err = e
            if attempt < 2:
                import time
                time.sleep(1.5 * (attempt + 1))
    if data is None:
        print(f"[ERROR] 请求反馈 API 失败 (page {page_round}): {last_err}")
        sys.exit(1)

    code = data.get("code")
    if code != 0:
        print(f"[ERROR] 接口返回业务错误: code={code}, msg={data.get('message')}")
        sys.exit(1)

    items = data.get("items", [])
    if not isinstance(items, list):
        print(f"[ERROR] items 字段非数组类型: {type(items)}")
        sys.exit(1)

    for item in items:
        if not isinstance(item, dict):
            continue
        item_id = item.get("id")
        if item_id and item_id not in seen_ids:
            seen_ids.add(item_id)
            all_items.append(item)
            up = item.get("updated_at") or ""
            up_dt = parse_iso_dt(up)
            if up_dt is not None and (latest_updated_dt is None or up_dt > latest_updated_dt):
                latest_updated_dt = up_dt
                latest_updated = up

    next_cursor = data.get("next_cursor")
    if not next_cursor:
        reached_end = True
        break
    if next_cursor in seen_cursors:
        print(f"[FATAL] 检测到重复分页游标，拒绝死循环: {next_cursor}")
        sys.exit(3)
    seen_cursors.add(next_cursor)
    cursor = next_cursor

if not reached_end and page_round >= max_pages:
    print(f"[FATAL] 分页拉取触及安全上限 {max_pages} 页（>5000 条），且游标未终止，拒绝静默截断！")
    sys.exit(3)

# 3. 门禁硬校验：ID 集合 Diff 比对 (W3 修复)
current_count = len(all_items)
added_ids = seen_ids - prev_ids
removed_ids = prev_ids - seen_ids

print(f"[INFO] 抓取完成: 轮数={page_round}, 当前条数={current_count}, 基线条数={prev_count}")
print(f"[INFO] 集合比对: 新增={len(added_ids)} 条, 缺失={len(removed_ids)} 条")

if len(removed_ids) > 0:
    if not force_mode:
        print(f"[FATAL] 数据回退门禁拦截: 检测到 {len(removed_ids)} 条历史反馈条目缺失: {sorted(list(removed_ids))}")
        print("[FATAL] 若为管理员在 Memos 中的合法删帖或合并操作，请执行: ./scripts/feedback_snapshot.sh --force 或 SNAPSHOT_FORCE=1")
        sys.exit(2)
    else:
        print(f"[WARN] 强制模式生效: 放行历史反馈条目删除变更 ({len(removed_ids)} 条)")

# 4. 生成统一结构、备份历史并原子覆写
now_iso = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
snapshot_data = {
    "code": 0,
    "api_version": 1,
    "updated_at": latest_updated if latest_updated != "1970-01-01T00:00:00Z" else now_iso,
    "generated_at": now_iso,
    "count": current_count,
    "items": all_items
}

out_dir = os.path.dirname(os.path.abspath(out_file))
tmp_path = None
try:
    with tempfile.NamedTemporaryFile(
        mode="w",
        encoding="utf-8",
        dir=out_dir,
        prefix=os.path.basename(out_file) + ".tmp.",
        suffix=".json",
        delete=False,
    ) as tf:
        tmp_path = tf.name
        json.dump(snapshot_data, tf, ensure_ascii=False, indent=2)
        tf.flush()
        os.fsync(tf.fileno())

    # 发布前二次自检：确认临时文件为合法 JSON 且计数严格自洽后再覆盖目标快照
    with open(tmp_path, "r", encoding="utf-8") as vf:
        verified = json.load(vf)
    verified_items = verified.get("items")
    if verified.get("code") != 0 or not isinstance(verified_items, list) or verified.get("count") != len(verified_items) or len(verified_items) != current_count:
        raise ValueError(f"快照发布前自检失败: count={verified.get('count')}, len={len(verified_items) if isinstance(verified_items, list) else None}, expected={current_count}")

    if os.path.exists(out_file):
        try:
            shutil.copy2(out_file, out_file + ".bak")
        except Exception as e:
            print(f"[WARN] 备份历史快照失败: {e}")

    os.chmod(tmp_path, 0o644)
    os.replace(tmp_path, out_file)
    tmp_path = None
finally:
    if tmp_path and os.path.exists(tmp_path):
        try:
            os.unlink(tmp_path)
        except OSError:
            pass

print(f"[SUCCESS] 反馈快照已原子更新至 {out_file} (总计 {current_count} 条)")
EOF
