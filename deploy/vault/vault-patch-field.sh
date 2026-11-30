#!/usr/bin/env bash
# LAN Vault 의 한 경로에 필드 하나만 PATCH(merge-patch — 다른 필드는 그대로)하고, 넣은 값이 파일과 같은지 확인한다(2026-11-30 —
# 사용자 "b로 해": 세션이 Vault 필드 입력을 이 스크립트로만 실행하게 권한 규칙을 이것 하나에 건다).
#   bash deploy/vault/vault-patch-field.sh <KV 경로(config/<앱>,lan · pmart/shared/lan/...)> <필드> <값 파일(deploy/lan/.secrets/...)>
# - 값은 파일에서만 읽는다(명령줄·화면·로그에 내지 않음). 끝 줄바꿈은 뺀다(서비스 경로 config/* 와 같은 형식). 공유 infra 사본처럼 파일
#   그대로가 필요한 경로는 es-search-infra-copy.sh 를 쓴다.
# - 값 파일은 deploy/lan/.secrets/ 아래만 받는다. 경로는 config/…,lan 또는 pmart/shared/lan/… 만.
# - 토큰: <pmart-project>/.pmart-vault/vault-root-token(ADR-0102). 끝나면 Vault 가 바뀌었으니 스냅샷을 새로 만든다.
set -euo pipefail
[ $# -eq 3 ] || { echo "사용: $0 <KV 경로> <필드> <값 파일>" >&2; exit 2; }
KV="$1"; FIELD="$2"; FILE="$3"
HERE="$(cd "$(dirname "$0")" && pwd)"; BACKEND="$(cd "$HERE/../.." && pwd)"; PROJECT="$(cd "$BACKEND/.." && pwd)"
SECRETS="$BACKEND/deploy/lan/.secrets"
case "$KV" in
  config/*,lan) MOUNT=config; SUB="${KV#config/}" ;;
  pmart/shared/lan/*) MOUNT=pmart; SUB="${KV#pmart/}" ;;
  *) echo "경로는 config/<앱>,lan 또는 pmart/shared/lan/... 만" >&2; exit 2 ;;
esac
REAL="$(cd "$(dirname "$FILE")" 2>/dev/null && pwd)/$(basename "$FILE")" || true
case "$REAL" in
  "$SECRETS"/*) ;;
  *) echo "값 파일은 deploy/lan/.secrets/ 아래만" >&2; exit 2 ;;
esac
[ -s "$REAL" ] || { echo "값 파일이 없거나 비었음: $(basename "$REAL")" >&2; exit 2; }
TOKEN_FILE="$PROJECT/.pmart-vault/vault-root-token"
[ -s "$TOKEN_FILE" ] || { echo "토큰 파일 없음: .pmart-vault/vault-root-token" >&2; exit 2; }
CA="$BACKEND/deploy/lan/tls/pmart-lan-root-ca.crt"
VAULT="${PMART_VAULT_ADDR:-https://192.168.0.34:8200}"
H="$(mktemp)"; trap 'rm -f "$H"' EXIT
printf 'header = "X-Vault-Token: %s"\n' "$(tr -d '\r\n' < "$TOKEN_FILE")" > "$H"
code="$(python -I -X utf8 -c 'import json,sys; print(json.dumps({"data":{sys.argv[1]:open(sys.argv[2],encoding="utf-8").read().strip()}}))' "$FIELD" "$REAL" \
  | curl -s -K "$H" --cacert "$CA" --ssl-revoke-best-effort -o /dev/null -w "%{http_code}" \
      -X PATCH -H 'Content-Type: application/merge-patch+json' --data-binary @- "$VAULT/v1/$MOUNT/data/$SUB")"
echo "PATCH $KV $FIELD → $code"
[ "$code" = 200 ] || exit 1
curl -s -K "$H" --cacert "$CA" --ssl-revoke-best-effort "$VAULT/v1/$MOUNT/data/$SUB" \
  | python -I -X utf8 -c 'import json,sys; d=json.load(sys.stdin)["data"]; v=d["data"].get(sys.argv[1]); f=open(sys.argv[2],encoding="utf-8").read().strip(); print("확인:", "same" if v==f else "diff", "— 판", d["metadata"]["version"], "필드", len(d["data"]))' "$FIELD" "$REAL"
