#!/usr/bin/env python3
"""API access log audit and bulk-operation anomaly detector for LiuKoushuiHub."""

from __future__ import annotations

import argparse
from collections import Counter, defaultdict
from datetime import datetime, timedelta, timezone
import json
import os
from typing import Any

DEFAULT_LOG_PATH = "/opt/1panel/apps/openresty/openresty/log/hub_api_audit.log"
DEFAULT_OUTPUT_PATH = "/var/log/liukoushui/api_audit_alert.json"


def _parse_iso_timestamp(raw: str) -> datetime | None:
    try:
        dt = datetime.fromisoformat(raw.strip())
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt.astimezone(timezone.utc)
    except ValueError:
        return None


def analyze_audit_lines(
    lines: list[str],
    *,
    now: datetime | None = None,
    window_minutes: int = 15,
    auth_fail_threshold: int = 10,
    delete_burst_threshold: int = 5,
    write_burst_threshold: int = 30,
) -> dict[str, Any]:
    ref_now = (now or datetime.now(timezone.utc)).astimezone(timezone.utc)
    cutoff = ref_now - timedelta(minutes=window_minutes)

    total_events = 0
    auth_failures_by_ip: Counter[str] = Counter()
    retired_client_hits: Counter[str] = Counter()
    delete_ops_by_ip: Counter[str] = Counter()
    write_ops_by_ip: Counter[str] = Counter()
    recent_samples: defaultdict[str, list[str]] = defaultdict(list)

    for line in lines:
        line = line.strip()
        if not line:
            continue
        parts = line.split("\t")
        if len(parts) < 5:
            continue
        ts = _parse_iso_timestamp(parts[0])
        if ts is None or ts < cutoff:
            continue

        total_events += 1
        ip = parts[1].strip()
        method = parts[2].strip().upper()
        uri = parts[3].strip()
        try:
            status = int(parts[4].strip())
        except ValueError:
            continue

        safe_uri = uri.split("?", 1)[0]
        if status in (401, 403):
            auth_failures_by_ip[ip] += 1
            if len(recent_samples[ip]) < 5:
                recent_samples[ip].append(f"{method} {safe_uri} -> {status}")
        if status == 426:
            retired_client_hits[ip] += 1

        if method == "DELETE" and status < 400:
            delete_ops_by_ip[ip] += 1
            if len(recent_samples[ip]) < 5:
                recent_samples[ip].append(f"DELETE {safe_uri} -> {status}")
        if method in ("POST", "PUT", "PATCH", "DELETE") and status < 400:
            if any(safe_uri.startswith(prefix) for prefix in ("/api/v1/tasks", "/api/v1/memos", "/api/notice")):
                write_ops_by_ip[ip] += 1

    alerts: list[dict[str, Any]] = []
    for ip, count in auth_failures_by_ip.items():
        if count >= auth_fail_threshold:
            alerts.append({
                "type": "auth_failure_burst",
                "ip": ip,
                "count": count,
                "samples": recent_samples[ip],
            })
    for ip, count in delete_ops_by_ip.items():
        if count >= delete_burst_threshold:
            alerts.append({
                "type": "bulk_delete_anomaly",
                "ip": ip,
                "count": count,
                "samples": recent_samples[ip],
            })
    for ip, count in write_ops_by_ip.items():
        if count >= write_burst_threshold:
            alerts.append({
                "type": "bulk_write_anomaly",
                "ip": ip,
                "count": count,
                "samples": recent_samples[ip],
            })

    return {
        "checked_at": ref_now.isoformat(),
        "window_minutes": window_minutes,
        "total_events": total_events,
        "retired_client_hits": dict(retired_client_hits),
        "auth_failures_by_ip": dict(auth_failures_by_ip),
        "alerts": alerts,
        "healthy": len(alerts) == 0,
    }


def write_report_atomic(output_path: str, payload: dict[str, Any]) -> None:
    parent = os.path.dirname(os.path.abspath(output_path))
    os.makedirs(parent, exist_ok=True)
    tmp_path = f"{output_path}.tmp.{os.getpid()}"
    with open(tmp_path, "w", encoding="utf-8") as fh:
        json.dump(payload, fh, ensure_ascii=False, indent=2)
        fh.write("\n")
    os.chmod(tmp_path, 0o644)
    os.replace(tmp_path, output_path)


def main() -> int:
    parser = argparse.ArgumentParser(description="Audit hub_api_audit.log for auth and bulk-op anomalies")
    parser.add_argument("--log-path", default=DEFAULT_LOG_PATH)
    parser.add_argument("--output", default=DEFAULT_OUTPUT_PATH)
    parser.add_argument("--window-minutes", type=int, default=15)
    parser.add_argument("--fail-on-alert", action="store_true")
    args = parser.parse_args()

    if os.path.isfile(args.log_path):
        with open(args.log_path, "r", encoding="utf-8", errors="ignore") as fh:
            report = analyze_audit_lines(fh, window_minutes=args.window_minutes)
    else:
        report = analyze_audit_lines([], window_minutes=args.window_minutes)
    write_report_atomic(args.output, report)
    if args.fail_on_alert and not report["healthy"]:
        print(f"ALERT: {json.dumps(report['alerts'], ensure_ascii=False)}")
        return 2
    print(f"OK: events={report['total_events']} alerts={len(report['alerts'])}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
