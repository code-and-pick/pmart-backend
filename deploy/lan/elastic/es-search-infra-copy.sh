#!/usr/bin/env bash
# 검색 ES 계정 비밀번호 파일(.secrets/es-search-*-password) 전부를 Vault 공유 사본 pmart/shared/lan/infra 에 맞춘다(백업·seed 지도와 같게 —
# 서비스는 이 사본을 읽지 않는다. 서비스가 읽는 config/<앱>,lan 은 es-security-vault.sh). 2026-11-30 — 사용자가 긴 한 줄을 붙여 넣다
# 상대 경로로 실패해 스크립트로("니가 명령어 수정해주던가"). **어느 폴더에서 실행해도 된다**(경로는 이 파일 위치 기준).
#   bash /c/development/pmart-project/pmart-backend/deploy/lan/elastic/es-search-infra-copy.sh           # 맞추기(다른 필드는 그대로 — PATCH)
#   bash /c/development/pmart-project/pmart-backend/deploy/lan/elastic/es-search-infra-copy.sh --check   # 비교만(쓰지 않음)
# 값은 파일 그대로(끝 줄바꿈 포함 — seed 지도 raw 와 같게. 2026-11-30 한 줄 명령으로 넣은 투영·주문·상품 3개는 줄바꿈이 빠져 있었다 — 이 스크립트가 맞춘다).
# 토큰: 셸의 VAULT_TOKEN, 없으면 <pmart-project>/.pmart-vault/vault-root-token 파일, 그것도 없으면 숨김 입력. 값·토큰은 화면에 내지 않는다.
set -euo pipefail
LAN="$(cd "$(dirname "$0")/.." && pwd)"
PROJECT="$(cd "$LAN/../../.." && pwd)"
CA="$LAN/tls/pmart-lan-root-ca.crt"
VAULT="${PMART_VAULT_URI:-https://192.168.0.34:8200}"
URL="$VAULT/v1/pmart/data/shared/lan/infra"
PY="$(command -v python || command -v python3 || command -v py)" || { echo "python 이 필요하다" >&2; exit 1; }
CHECK=0; [ "${1:-}" = "--check" ] && CHECK=1

TMP="$(mktemp -d)"; chmod 700 "$TMP"; trap 'rm -rf "$TMP"' EXIT
if [ -z "${VAULT_TOKEN:-}" ] && [ -f "$PROJECT/.pmart-vault/vault-root-token" ]; then
  VAULT_TOKEN="$(tr -d '\r\n' < "$PROJECT/.pmart-vault/vault-root-token")"
fi
if [ -z "${VAULT_TOKEN:-}" ]; then read -rsp "Vault 관리자(또는 root) 토큰 — 입력은 보이지 않음: " VAULT_TOKEN; echo; fi
(umask 077; printf 'header = "X-Vault-Token: %s"\n' "$VAULT_TOKEN" > "$TMP/h"); unset VAULT_TOKEN
v() { curl -s -K "$TMP/h" --cacert "$CA" --ssl-revoke-best-effort "$@"; }

files=("$LAN"/.secrets/es-search-*-password)
[ -f "${files[0]}" ] || { echo "비밀번호 파일 없음: $LAN/.secrets/es-search-*-password" >&2; exit 1; }
# 지금 Vault 값과 비교(같음·다름·없음 — 값은 내지 않음)
v "$URL" > "$TMP/now.json"
"$PY" -I - "$TMP/now.json" "${files[@]}" > "$TMP/plan" <<'EOF'
import json, os, sys
now = json.load(open(sys.argv[1])).get("data", {}).get("data", {})
for f in sys.argv[2:]:
    k = os.path.basename(f)
    want = open(f, newline="").read()
    print(k, "same" if now.get(k) == want else ("diff" if k in now else "missing"))
EOF
cat "$TMP/plan"
need="$(grep -cv ' same$' "$TMP/plan" || true)"
if [ "$need" = 0 ]; then echo "끝 — 모두 같음(바꿀 것 없음)"; exit 0; fi
if [ "$CHECK" = 1 ]; then echo "다른 것 $need 개(--check — 쓰지 않음)"; exit 3; fi
"$PY" -I -c 'import json,os,sys; print(json.dumps({"data":{os.path.basename(f):open(f, newline="").read() for f in sys.argv[1:]}}))' "${files[@]}" \
  | v -o /dev/null -w '%{http_code}\n' -X PATCH -H 'Content-Type: application/merge-patch+json' --data-binary @- "$URL" > "$TMP/code"
code="$(cat "$TMP/code")"
case "$code" in 2??) echo "PATCH $code" ;; *) echo "실패 $code — 토큰 권한·Vault(sealed?) 확인" >&2; exit 1 ;; esac
v "$URL" > "$TMP/now.json"
"$PY" -I - "$TMP/now.json" "${files[@]}" <<'EOF'
import json, os, sys
now = json.load(open(sys.argv[1]))["data"]["data"]
bad = [os.path.basename(f) for f in sys.argv[2:] if now.get(os.path.basename(f)) != open(f, newline="").read()]
print("확인: 모두 같음" if not bad else "확인 실패: " + ", ".join(bad))
sys.exit(1 if bad else 0)
EOF
echo "끝 — Vault 가 바뀌었으니 스냅샷을 새로 만들고 드라이브 링크를 바꾼다(docs/vault/2026-11-30-vault-commands.md §3)"
