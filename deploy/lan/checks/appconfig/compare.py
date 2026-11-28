#!/usr/bin/env python3
"""config-server Vault-only 시험(2026-11-29) — 앱마다 지금 config-server(:8888, Git + Vault)와 시험 서버(:8889, Vault 만)가
주는 설정을 합친 결과(서비스가 받는 값)를 키·값 단위로 대조한다. 값은 내지 않는다(다르면 키 이름과 sha256 앞 8자만).

  python deploy/lan/checks/appconfig/compare.py [--apps a,b]
"""
import argparse
import base64
import glob
import hashlib
import json
import os
import sys
import urllib.request

LAN = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from export_bundle import apps_from_repo  # noqa: E402


def merged(url, app, auth):
    req = urllib.request.Request(f"{url}/{app}/lan", headers={"Authorization": auth})
    env = json.load(urllib.request.urlopen(req, timeout=60))
    m = {}
    for s in reversed(env["propertySources"]):
        m.update(s["source"])
    return m, [s["name"] for s in env["propertySources"]]


def h(v):
    return hashlib.sha256(json.dumps(v, sort_keys=True).encode()).hexdigest()[:8]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--apps", default="")
    a = ap.parse_args()
    ip = next(l.split()[1] for l in open(os.path.join(LAN, "placement.conf"), encoding="utf-8") if l.startswith("pc4 "))
    pw = open(os.path.join(LAN, ".secrets", "config-password"), encoding="utf-8").read().strip()
    auth = "Basic " + base64.b64encode(f"pmart:{pw}".encode()).decode()
    apps = a.apps.split(",") if a.apps else apps_from_repo(os.path.join(LAN, ".config-repo"))
    sys.stdout.reconfigure(encoding="utf-8")
    same = 0
    for app in apps:
        g, gn = merged(f"http://{ip}:8888", app, auth)
        v, vn = merged(f"http://{ip}:8889", app, auth)
        only_g = sorted(set(g) - set(v))
        only_v = sorted(set(v) - set(g))
        diff = sorted(k for k in set(g) & set(v) if g[k] != v[k])
        # 값은 같고 형만 다른 것(예 8080 ↔ "8080")은 따로 센다 — 서비스 바인딩에는 같은 값
        typ = [k for k in diff if str(g[k]) == str(v[k])]
        real = [k for k in diff if k not in typ]
        if not (only_g or only_v or real):
            same += 1
            note = f" (형만 다름 {len(typ)})" if typ else ""
            print(f"같음  {app}: 키 {len(g)}{note}")
        else:
            print(f"다름  {app}: 키 {len(g)}/{len(v)} · Git쪽만 {only_g[:5]} · Vault쪽만 {only_v[:5]} · 값 다름 "
                  f"{[(k, h(g[k]), h(v[k])) for k in real[:5]]}")
            print(f"      출처 8888 {gn}\n      출처 8889 {vn}")
    print(f"\n앱 {len(apps)}개 중 같음 {same}")


if __name__ == "__main__":
    main()
