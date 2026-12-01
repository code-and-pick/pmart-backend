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
APPS="search-service chunking-service embedding-service hybrid-query-service" # 2026-12-01 rag-query-service → hybrid-query-service(ES 계정 이름 pmart-rag-query 는 그대로)
PY="$(command -v python || command -v python3 || command -v py)" || { echo "python 이 필요하다" >&2; exit 1; }

TMP="$(mktemp -d "$SECRETS/.es-vault.XXXXXX")"; chmod 700 "$TMP"; trap 'rm -rf "$TMP"' EXIT
if [ -z "${VAULT_TOKEN:-}" ]; then read -rsp "Vault 관리자(또는 root) 토큰 — 입력은 보이지 않음: " VAULT_TOKEN; echo; fi
(umask 077; printf 'header = "X-Vault-Token: %s"\n' "$VAULT_TOKEN" > "$TMP/h.curlrc"); unset VAULT_TOKEN
v() { curl -s -K "$TMP/h.curlrc" --cacert "$CA" --ssl-revoke-best-effort "$@"; }
[ "$(v -o /dev/null -w '%{http_code}' "$VAULT/v1/auth/token/lookup-self")" = 200 ] || { echo "토큰이 안 맞거나 Vault 에 닿지 않음(sealed?)" >&2; exit 1; }

for app in $APPS; do
  key="${app%-service}"; [ "$app" = search-service ] && key=search-service; [ "$app" = hybrid-query-service ] && key=rag-query
  f="$SECRETS/es-search-$key-password"; [ -f "$f" ] || { echo "비밀번호 파일 없음: $f — init-secrets.sh 먼저" >&2; exit 1; }
  url="$VAULT/v1/config/data/$app,lan"
  # 서비스 계정 외 전용 계정 비밀번호(같은 경로, "필드=키" 쌍): search-service 투영(ADR-0103 C1),
  # rag-query 주문 읽기·상품 검색(2026-11-30 사용자 "주문읽기도 떼어내줘" — 계정 분리, 상품 계정은 단계 3 부터 씀)
  extras=""
  [ "$app" = search-service ] && extras="pmart.search.projection.elasticsearch.password=search-projection"
  [ "$app" = hybrid-query-service ] && extras="pmart.rag-query.orders.elasticsearch.password=rag-orders pmart.rag-query.products.elasticsearch.password=rag-product"
  pairs="pmart.elasticsearch.password=$f"
  for e in $extras; do
    ef="$SECRETS/es-search-${e#*=}-password"; [ -f "$ef" ] || { echo "비밀번호 파일 없음: $ef — init-secrets.sh 먼저" >&2; exit 1; }
    pairs="$pairs ${e%%=*}=$ef"
  done
  body() { "$PY" -I -c 'import json,sys
d={a.split("=",1)[0]:open(a.split("=",1)[1]).read().strip() for a in sys.argv[1:]}
print(json.dumps({"data":d}))' $pairs; }
  code="$(v -o /dev/null -w '%{http_code}' "$url")"
  case "$code" in
    200) code="$(body | v -o /dev/null -w '%{http_code}' -X PATCH -H 'Content-Type: application/merge-patch+json' --data-binary @- "$url")"; how="필드 추가" ;;
    404) code="$(body | v -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' --data-binary @- "$url")"; how="새 경로" ;;
    *) echo "실패 $code: config/$app,lan 읽기" >&2; exit 1 ;;
  esac
  case "$code" in 2??) ;; *) echo "실패 $code: config/$app,lan 쓰기" >&2; exit 1 ;; esac
  same="$(v "$url" | "$PY" -I -c 'import json,sys; d=json.load(sys.stdin)["data"]["data"]
ok=all(d.get(a.split("=",1)[0])==open(a.split("=",1)[1]).read().strip() for a in sys.argv[1:])
print("same" if ok else "diff")' $pairs)"
  echo "config/$app,lan — $how, 확인: $same"
  [ "$same" = same ] || exit 1
done
echo "끝 — 네 서비스 pmart.elasticsearch.password + search-service 투영 계정 + rag-query 주문·상품 계정"
