#!/usr/bin/env python3
"""刷新内置 GKD 社区规则离线快照。

用法: python scripts/export_gkd_sources.py
需要: pip install json5

产物:
  app/src/main/assets/gkd/<id>.json     紧凑规则（与 GkdParser.toCompact 同格式，规则 id 带 "<id>:" 源前缀）
  app/src/main/assets/gkd/sources.json  来源元数据（仓库 / commit / 日期 / 规则数 / license 说明）

Lin-arm 默认源沿用 app/src/main/assets/gkd-rules.json（在线更新也写回该文件），
本脚本只补它的元数据，不覆盖规则内容。

规则版权归各上游作者及贡献者所有，本项目只做离线快照与署名，不重新授权；
各上游 README 的使用条件（部分写明仅供学习交流 / 禁止传播）以其仓库为准。
"""
import hashlib
import json
import os
import sys
import time
import urllib.request
from datetime import datetime, timezone

try:
    import json5
except ImportError:
    sys.exit("pip install json5")

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import export_gkd  # noqa: E402

ASSETS = os.path.join(HERE, "..", "app", "src", "main", "assets")
OUT_DIR = os.path.join(ASSETS, "gkd")
API = "https://api.github.com/repos/"
RAW = "https://raw.githubusercontent.com/"

# id, 仓库, 显示名, 作者, 描述, license/声明
SOURCES = [
    {
        "id": "dear-ded",
        "repo": "Dear-Ded/gkd-subscription",
        "name": "清净",
        "author": "Dear-Ded",
        "description": "社区聚合订阅（清净），规则量最大",
        "license": "仓库未统一声明许可证；聚合来源含 MIT / GPL-3.0，其余以各原作者声明为准",
    },
    {
        "id": "664873568",
        "repo": "664873568/gkd-subscription",
        "name": "664873568 订阅",
        "author": "664873568",
        "description": "个人维护的 GKD 规则订阅，按应用拆分源文件",
        "license": "仓库未声明许可证；版权归原作者，仅供学习交流",
        # 该源分组名不使用 GKD 官方 11 分类前缀（全部会落到「其他」），
        # 启用时由源开关直接控制，不按分类二次过滤。
        "uncategorized": True,
    },
    {
        "id": "ltt2077",
        "repo": "ltt2077/gkd-merged",
        "name": "ltt2077 聚合",
        "author": "ltt2077",
        "description": "多来源聚合（ganlin / AIsouler / 言木七等），含来源声明",
        "license": "仓库不统一重新授权；ganlin 来源 MIT，其余以各来源仓库说明为准",
    },
]

LIN_ARM = {
    "id": "lin-arm",
    "repo": "Lin-arm/GKD_subscription",
    "name": "Lin-arm 默认订阅",
    "author": "Lin-arm",
    "description": "默认内置订阅，同源支持在线更新",
    "license": "仓库未声明 SPDX 许可证；README 声明禁止在国内平台传播，仅供学习交流",
}


def get(url, raw=False):
    last = None
    for attempt in range(4):
        try:
            req = urllib.request.Request(url, headers={
                "User-Agent": "kdclash-fetch-gkd",
                "Accept": "application/vnd.github.raw+json" if raw else "application/vnd.github+json",
            })
            with urllib.request.urlopen(req, timeout=90) as r:
                return r.read()
        except Exception as e:  # noqa: BLE001
            last = e
            time.sleep(2 * (attempt + 1))
    raise last


def latest_commit(repo):
    c = json.loads(get(API + repo + "/commits/main"))
    return c["sha"], c["commit"]["committer"]["date"]


def convert(text, prefix, uncategorized=False):
    data = json5.loads(text)
    rows = []
    for app in data.get("apps") or []:
        pkg = app.get("id") or ""
        name = app.get("name") or pkg
        for g in app.get("groups") or []:
            rows.extend(export_gkd.expand(pkg, name, g))
    for g in data.get("globalGroups") or []:
        rows.extend(export_gkd.expand("*", "全局", g))
    seen = set()
    out = []
    for i, r in enumerate(rows):
        rid = prefix + ":" + (r.get("id") or str(i))
        if rid in seen:
            rid = rid + ":" + str(i)
        seen.add(rid)
        r["id"] = rid
        if not r.get("match") and not r.get("andMatch"):
            continue
        if uncategorized:
            r["enabled"] = True
        out.append(r)
    meta = {
        "format": 4,
        "version": data.get("version"),
        "source": data.get("name") or "",
        "rules": out,
    }
    return json.dumps(meta, ensure_ascii=False, separators=(",", ":")), len(out), len(rows)


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    result = []

    # Lin-arm：只读现有快照计数并补元数据
    lin_path = os.path.join(ASSETS, "gkd-rules.json")
    lin_data = json.loads(open(lin_path, encoding="utf-8").read())
    sha, date = latest_commit(LIN_ARM["repo"])
    result.append({
        "id": LIN_ARM["id"],
        "name": LIN_ARM["name"],
        "author": LIN_ARM["author"],
        "repoUrl": "https://github.com/" + LIN_ARM["repo"],
        "description": LIN_ARM["description"],
        "ruleCount": len(lin_data.get("rules") or []),
        "updatedAt": date[:10],
        "license": LIN_ARM["license"],
        "bundled": True,
        "snapshot": "gkd-rules.json",
        "commit": sha,
        "upstreamVersion": lin_data.get("version"),
    })

    for s in SOURCES:
        sha, date = latest_commit(s["repo"])
        body = get(RAW + s["repo"] + "/" + sha + "/dist/gkd.json5", raw=True)
        text = body.decode("utf-8", "replace")
        compact, count, raw_count = convert(text, s["id"], bool(s.get("uncategorized")))
        name = s["id"] + ".json"
        with open(os.path.join(OUT_DIR, name), "w", encoding="utf-8") as f:
            f.write(compact)
        result.append({
            "id": s["id"],
            "name": s["name"],
            "author": s["author"],
            "repoUrl": "https://github.com/" + s["repo"],
            "description": s["description"],
            "ruleCount": count,
            "updatedAt": date[:10],
            "license": s["license"],
            "bundled": True,
            "snapshot": "gkd/" + name,
            "commit": sha,
            "upstreamVersion": json5.loads(text).get("version"),
            "categorized": not bool(s.get("uncategorized")),
            "sha256": hashlib.sha256(body).hexdigest(),
        })
        print(s["id"], "rows", count, "rawExpanded", raw_count, "commit", sha[:10], "date", date)

    with open(os.path.join(OUT_DIR, "sources.json"), "w", encoding="utf-8") as f:
        json.dump({
            "generatedAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "note": "规则版权归各上游作者及贡献者所有；本项目仅做离线快照与署名，不重新授权。",
            "sources": result,
        }, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print("sources", len(result))


if __name__ == "__main__":
    main()
