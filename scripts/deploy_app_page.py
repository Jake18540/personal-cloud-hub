# [DEPRECATED 2026-12-26] Halo 2 (1Panel-halo-dLif / halo_mew38c) 已下线，
# 客户端下载页已迁移至 VanBlog custom_pages，请改用 scripts/deploy_vanblog_pages.py。
import argparse
import datetime

from create_app_page import build_app_page_html
from halo_deploy_utils import (
    build_halo_page_deploy_sql,
    execute_sql_transactional,
    fetch_existing_extension,
    fetch_primary_menu_data,
    restart_halo_and_wait_ready,
)

# 使用固定的权威唯一标识符，确保增量部署时幂等覆盖，杜绝产生重复页面与幽灵版本
page_id = "hub-app-download"
snapshot_id = "hub-app-download-snapshot"
menu_item_id = "menu-item-hub-download"

print(f"✨ 目标 SinglePage ID: {page_id}")
print(f"✨ 目标 Snapshot ID: {snapshot_id}")

now_iso = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.%fZ")

# 读取生成的动态 HTML 内容
html_content = build_app_page_html()

singlepage_data = {
    "spec": {
        "title": "客户端下载",
        "slug": "download",
        "releaseSnapshot": snapshot_id,
        "headSnapshot": snapshot_id,
        "baseSnapshot": snapshot_id,
        "owner": "liukoushui",
        "template": "",
        "cover": "",
        "deleted": False,
        "publish": True,
        "publishTime": now_iso,
        "pinned": False,
        "allowComment": False,
        "visible": "PUBLIC",
        "priority": 0,
        "excerpt": {
            "autoGenerate": False,
            "raw": "LiuKoushuiHub 移动客户端官方发布与下载页面，集成 Halo 博客极速浏览、创作工作台与 Vikunja 云端待办管理。"
        },
        "htmlMetas": []
    },
    "status": {
        "phase": "PUBLISHED",
        "conditions": [
            {
                "type": "PUBLISHED",
                "status": "TRUE",
                "lastTransitionTime": now_iso,
                "message": "SinglePage published successfully.",
                "reason": "Published"
            }
        ],
        "permalink": "/download",
        "excerpt": "LiuKoushuiHub 移动客户端官方发布与下载页面，集成 Halo 博客极速浏览、创作工作台与 Vikunja 云端待办管理。",
        "inProgress": False,
        "contributors": ["liukoushui"],
        "lastModifyTime": now_iso
    },
    "apiVersion": "content.halo.run/v1alpha1",
    "kind": "SinglePage",
    "metadata": {
        "finalizers": ["single-page-protection"],
        "name": page_id,
        "labels": {
            "content.halo.run/published": "true",
            "content.halo.run/deleted": "false",
            "content.halo.run/visible": "PUBLIC",
            "content.halo.run/owner": "liukoushui"
        },
        "annotations": {
            "content.halo.run/last-released-snapshot": snapshot_id,
            "content.halo.run/preferred-editor": "default"
        },
        "version": 1,
        "creationTimestamp": now_iso
    }
}

snapshot_data = {
    "spec": {
        "subjectRef": {
            "group": "content.halo.run",
            "version": "v1alpha1",
            "kind": "SinglePage",
            "name": page_id
        },
        "rawType": "HTML",
        "rawPatch": html_content,
        "contentPatch": html_content,
        "lastModifyTime": now_iso,
        "owner": "liukoushui",
        "contributors": ["liukoushui"]
    },
    "apiVersion": "content.halo.run/v1alpha1",
    "kind": "Snapshot",
    "metadata": {
        "name": snapshot_id,
        "annotations": {
            "content.halo.run/keep-raw": "true"
        },
        "creationTimestamp": now_iso
    }
}

counter_data = {
    "visit": 1,
    "upvote": 0,
    "totalComment": 0,
    "approvedComment": 0,
    "apiVersion": "metrics.halo.run/v1alpha1",
    "kind": "Counter",
    "metadata": {
        "name": f"singlepages.content.halo.run/{page_id}",
        "version": 1,
        "creationTimestamp": now_iso
    }
}

menu_item_data = {
    "spec": {
        "displayName": "📱 客户端",
        "href": "/download",
        "priority": 5,
        "menuName": "primary",
        "children": []
    },
    "status": {
        "displayName": "📱 客户端",
        "href": "/download"
    },
    "apiVersion": "v1alpha1",
    "kind": "MenuItem",
    "metadata": {
        "name": menu_item_id,
        "labels": {
            "halo.run/menu-item-hierarchy-migrated": "true"
        },
        "version": 1,
        "creationTimestamp": now_iso
    }
}

existing_sp, _ = fetch_existing_extension(f"/registry/content.halo.run/singlepages/{page_id}")
existing_sn, _ = fetch_existing_extension(f"/registry/content.halo.run/snapshots/{snapshot_id}")
existing_mi, _ = fetch_existing_extension(f"/registry/menuitems/{menu_item_id}")
primary_menu_data = fetch_primary_menu_data()

sql_content = build_halo_page_deploy_sql(
    page_id=page_id,
    snapshot_id=snapshot_id,
    menu_item_id=menu_item_id,
    singlepage_data=singlepage_data,
    snapshot_data=snapshot_data,
    counter_data=counter_data,
    menu_item_data=menu_item_data,
    primary_menu_data=primary_menu_data,
    existing_singlepage=existing_sp,
    existing_snapshot=existing_sn,
    existing_menu_item=existing_mi,
)

parser = argparse.ArgumentParser(description="Deploy /download page into Halo MariaDB")
parser.add_argument("--no-restart", action="store_true", help="Write DB only; caller handles single Halo restart & health wait")
args = parser.parse_args()

execute_sql_transactional(sql_content)

if args.no_restart:
    print("⏭️ 已写入 /download 扩展记录（跳过单独重启 Halo，由发版脚本统一重启并探活）")
else:
    restart_halo_and_wait_ready(["https://example.com/download"])
