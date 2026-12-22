#!/usr/bin/env python3
"""刷新内置秋风广告规则（TG-Twilight/AWAvenue-Ads-Rule，GPL-3.0）。

用法: python scripts/fetch_awa_ads.py
产物:
  app/src/main/assets/awa-ads.txt                      上游 AWAvenue-Ads-Rule.txt 原样快照
  app/src/main/assets/licenses/AWAvenue-Ads-Rule.LICENSE  上游 LICENSE
  app/src/main/assets/awa-ads.meta.json                 来源 / commit / 日期 / 行数 / sha256
"""
import hashlib
import json
import os
import sys
import urllib.request
from datetime import datetime, timezone

REPO = "TG-Twilight/AWAvenue-Ads-Rule"
BRANCH = "main"
FILE = "AWAvenue-Ads-Rule.txt"
API = "https://api.github.com/repos/" + REPO
RAW = "https://raw.githubusercontent.com/" + REPO
HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, "..", "app", "src", "main", "assets")


def get(url, raw=False):
    req = urllib.request.Request(url, headers={
        "User-Agent": "kdclash-fetch-awa",
        "Accept": "application/vnd.github.raw+json" if raw else "application/vnd.github+json",
    })
    with urllib.request.urlopen(req, timeout=60) as r:
        return r.read()


def main():
    commit = json.loads(get(API + "/commits/" + BRANCH))
    sha = commit["sha"]
    date = commit["commit"]["committer"]["date"]
    body = get(RAW + "/" + sha + "/" + FILE, raw=True)
    lic = get(RAW + "/" + sha + "/LICENSE", raw=True)
    out = os.path.join(ASSETS, "awa-ads.txt")
    lic_out = os.path.join(ASSETS, "licenses", "AWAvenue-Ads-Rule.LICENSE")
    os.makedirs(os.path.dirname(lic_out), exist_ok=True)
    with open(out, "wb") as f:
        f.write(body)
    with open(lic_out, "wb") as f:
        f.write(lic)
    lines = body.decode("utf-8", "replace").splitlines()
    rule_lines = [l for l in lines if l.strip() and not l.lstrip().startswith(("!", "#", "["))]
    meta = {
        "repo": REPO,
        "repoUrl": "https://github.com/" + REPO,
        "file": FILE,
        "branch": BRANCH,
        "commit": sha,
        "commitDate": date,
        "license": "GPL-3.0",
        "licenseFile": "licenses/AWAvenue-Ads-Rule.LICENSE",
        "sha256": hashlib.sha256(body).hexdigest(),
        "bytes": len(body),
        "ruleLines": len(rule_lines),
        "fetchedAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    }
    with open(os.path.join(ASSETS, "awa-ads.meta.json"), "w", encoding="utf-8") as f:
        json.dump(meta, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(json.dumps(meta, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    sys.exit(main())
