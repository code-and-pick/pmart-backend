#!/usr/bin/env bash
# 검색 ES 서비스 계정 비밀번호를 Vault 에 넣는다 — config-server 가 읽는 config/<앱>,lan 의 필드 pmart.elasticsearch.password(ADR-0101).
# 사용자가 PC 1 별도 터미널에서 실행한다(토큰은 숨김 입력). 값은 .secrets/es-search-<키>-password 에서 표준입력으로만 — 화면·명령줄·로그에 없다.
#   bash deploy/lan/elastic/es-security-vault.sh
# 경로가 있으면 그 필드만 더하고(PATCH — 다른 필드 그대로), 없으면 새로 만든다. 끝나면 Vault 값이 파일과 같은지 확인(값은 내지 않음).
set -euo pipefail
cd "$(dirname "$0")/../../.."
LAN=deploy/lan
SECRETS=$LAN/.secrets
CA=$LAN/tls/pmart-lan-root-ca.crt
VAULT="${PMART_VAULT_URI:-https://192.168.0.34:8200}"
APPS="search-service chunking-service embedding-service rag-query-service"
PY="$(command -v python || command -v python3 || command -v py)" || { echo "python 이 필요하다" >&2; exit 1; }

TMP="$(mktemp -d "$SECRETS/.es-vault.XXXXXX")"; chmod 700 "$TMP"; trap 'rm -rf "$TMP"' EXIT
if [ -z "${VAULT_TOKEN:-}" ]; then read -rsp "Vault 관리자(또는 root) 토큰 — 입력은 보이지 않음: " VAULT_TOKEN; echo; fi
(umask 077; printf 'header = "X-Vault-Token: %s"\n' "$VAULT_TOKEN" > "$TMP/h.curlrc"); unset VAULT_TOKEN
v() { curl -s -K "$TMP/h.curlrc" --cacert "$CA" --ssl-revoke-best-effort "$@"; }
[ "$(v -o /dev/null -w '%{http_code}' "$VAULT/v1/auth/token/lookup-self")" = 200 ] || { echo "토큰이 안 맞거나 Vault 에 닿지 않음(sealed?)" >&2; exit 1; }

for app in $APPS; do
  key="${app%-service}"; [ "$app" = search-service ] && key=search-service
  f="$SECRETS/es-search-$key-password"; [ -f "$f" ] || { echo "비밀번호 파일 없음: $f — init-secrets.sh 먼저" >&2; exit 1; }
  url="$VAULT/v1/config/data/$app,lan"
  # search-service 는 업무 투영 전용 계정 비밀번호도 같은 경로에(ADR-0103 C1, pmart.search.projection.elasticsearch.password)
  f2=""; [ "$app" = search-service ] && f2="$SECRETS/es-search-search-projection-password"
  [ -z "$f2" ] || [ -f "$f2" ] || { echo "비밀번호 파일 없음: $f2 — init-secrets.sh 먼저" >&2; exit 1; }
  body() { "$PY" -I -c 'import json,sys
d={"pmart.elasticsearch.password":open(sys.argv[1]).read().strip()}
if len(sys.argv)>2 and sys.argv[2]: d["pmart.search.projection.elasticsearch.password"]=open(sys.argv[2]).read().strip()
print(json.dumps({"data":d}))' "$f" "$f2"; }
  code="$(v -o /dev/null -w '%{http_code}' "$url")"
  case "$code" in
    200) code="$(body | v -o /dev/null -w '%{http_code}' -X PATCH -H 'Content-Type: application/merge-patch+json' --data-binary @- "$url")"; how="필드 추가" ;;
    404) code="$(body | v -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' --data-binary @- "$url")"; how="새 경로" ;;
    *) echo "실패 $code: config/$app,lan 읽기" >&2; exit 1 ;;
  esac
  case "$code" in 2??) ;; *) echo "실패 $code: config/$app,lan 쓰기" >&2; exit 1 ;; esac
  same="$(v "$url" | "$PY" -I -c 'import json,sys; d=json.load(sys.stdin)["data"]["data"]; ok=d.get("pmart.elasticsearch.password")==open(sys.argv[1]).read().strip()
ok=ok and (len(sys.argv)<3 or not sys.argv[2] or d.get("pmart.search.projection.elasticsearch.password")==open(sys.argv[2]).read().strip())
print("same" if ok else "diff")' "$f" "$f2")"
  echo "config/$app,lan — $how, 확인: $same"
  [ "$same" = same ] || exit 1
done
echo "끝 — 네 서비스 pmart.elasticsearch.password + search-service 투영 계정"
