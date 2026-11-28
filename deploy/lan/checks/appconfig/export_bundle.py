#!/usr/bin/env python3
"""config-server Vault-only 시험(2026-11-29) — 지금 LAN config-server(Git + Vault)가 내려주는 값을 Vault 경로별 묶음으로.

  python deploy/lan/checks/appconfig/export_bundle.py [--out deploy/lan/.secrets/appconfig-bundle]

- 지금 config-server(pc4 :8888)의 /<앱>/lan 응답을 그대로 쓴다: Git 출처(파일, {cipher} 는 서버가 이미 복호화) + Vault 출처(config/<앱>,lan).
  그래서 서비스가 지금 받는 값과 같다. 파일 하나 = Vault 경로 하나:
    application.yml → application, application-lan.yml → application,lan, <앱>.yml → <앱>, <앱>-lan.yml → <앱>,lan
  같은 경로에 Git·Vault 가 둘 다 있으면 Vault 값(지금 서비스가 받는 값 — config-server 에서 Vault 가 우선)을 쓴다.
- **비밀이 들어 있다** → 기본 출력은 deploy/lan/.secrets/ 아래(git 제외). Vault 에 넣은 뒤 지운다(appconfig-load.sh 가 지우지는 않는다).
- 화면에는 경로·키 수만 낸다(값은 내지 않는다).
"""
import argparse
import base64
import glob
import json
import os
import sys
import urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", "..", ".."))
LAN = os.path.join(ROOT, "deploy", "lan")


def apps_from_repo(repo):
    names = set()
    for f in glob.glob(os.path.join(repo, "*.yml")):
        n = os.path.basename(f)[:-4]
        if n.startswith("application") or n.endswith("-local") or n.endswith("-prod"):
            continue
        names.add(n[:-4] if n.endswith("-lan") else n)
    return sorted(names)


def vault_path(source_name):
    """config-server 출처 이름 → Vault 경로."""
    if source_name.startswith("vault:"):
        return source_name[len("vault:"):]
    f = source_name.rsplit("/", 1)[-1]
    if not f.endswith(".yml"):
        raise SystemExit(f"알 수 없는 출처: {source_name}")
    n = f[:-4]
    return n[:-4] + ",lan" if n.endswith("-lan") else n


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default=None, help="config-server(기본 placement 의 pc4 :8888)")
    ap.add_argument("--out", default=os.path.join(LAN, ".secrets", "appconfig-bundle"))
    a = ap.parse_args()
    if a.url is None:
        ip = next(l.split()[1] for l in open(os.path.join(LAN, "placement.conf"), encoding="utf-8")
                  if l.startswith("pc4 "))
        a.url = f"http://{ip}:8888"
    pw = open(os.path.join(LAN, ".secrets", "config-password"), encoding="utf-8").read().strip()
    auth = "Basic " + base64.b64encode(f"pmart:{pw}".encode()).decode()
    apps = apps_from_repo(os.path.join(LAN, ".config-repo"))

    bundle = {}   # 경로 → {키: 값}
    seen_by = {}  # 경로 → 처음 본 앱(application* 은 앱마다 같아야 한다)
    for app in apps:
        req = urllib.request.Request(f"{a.url}/{app}/lan", headers={"Authorization": auth})
        env = json.load(urllib.request.urlopen(req, timeout=60))
        per_app = {}
        # 낮은 우선순위부터(뒤에서 앞으로) — 같은 경로의 Git 위에 Vault 를 덮는다
        for s in reversed(env["propertySources"]):
            p = vault_path(s["name"])
            per_app.setdefault(p, {}).update(s["source"])
        for p, kv in per_app.items():
            bad = [k for k in kv if str(k).startswith("invalid.")]
            if bad:
                raise SystemExit(f"{app}: 복호화 실패 값이 있다({p}, {len(bad)}개) — 중단")
            if p in bundle:
                if bundle[p] != kv:
                    raise SystemExit(f"경로 {p} 가 앱 {seen_by[p]} 와 {app} 에서 다르다 — 중단")
            else:
                bundle[p], seen_by[p] = kv, app

    os.makedirs(a.out, exist_ok=True)
    for f in glob.glob(os.path.join(a.out, "*.json")):
        os.remove(f)
    for p, kv in sorted(bundle.items()):
        with open(os.path.join(a.out, p + ".json"), "w", encoding="utf-8", newline="\n") as fh:
            json.dump(kv, fh, ensure_ascii=False, indent=1, sort_keys=True)
    sys.stdout.reconfigure(encoding="utf-8")
    print(f"앱 {len(apps)}개 → Vault 경로 {len(bundle)}개, 키 {sum(len(v) for v in bundle.values())}개 → {a.out}")
    for p in ("application", "application,lan"):
        print(f"  {p}: 키 {len(bundle.get(p, {}))}")


if __name__ == "__main__":
    main()
