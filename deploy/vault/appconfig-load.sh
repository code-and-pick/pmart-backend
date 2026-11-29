#!/usr/bin/env bash
# config-server Vault-only 시험(2026-11-29, 사용자 "Vault 만(Eum 그대로)" → "LAN 에서 시험") — pc2 에서 관리자 토큰으로 한 번.
#
#   ./appconfig-load.sh <묶음 폴더>     # PC 1 export_bundle.py 가 만든 <경로>.json 들(비밀 포함 — 넣은 뒤 폴더를 지운다)
#
# 하는 일
#   1. KV v2 마운트 appconfig/ (없으면) — 지금 config/(ADR-0101, 지금 config-server 가 읽는 비밀)와 따로 둔다.
#      config/ 에 일반 설정까지 넣으면 지금 config-server 가 Vault 를 우선해 Git 에서 고친 값이 조용히 무시되기 때문.
#   2. 정책 config-server-vault-only(appconfig/data/* 읽기만), AppRole config-server-vault(토큰 1h·최대 24h, secret-id 만료 없음 — 2026-11-29 사용자, IP 묶음 없음)
#   3. 묶음의 파일 하나 = 경로 하나로 kv put(같은 경로는 통째로 바꾼다 — 시험 데이터라 다시 넣어도 된다)
# 관리자 토큰은 숨김 입력(또는 셸의 VAULT_TOKEN). 값·토큰은 화면·로그에 내지 않는다(키 수만).
set -euo pipefail
cd "$(dirname "$0")"
dir="${1:?묶음 폴더}"
[ -d "$dir" ] || { echo "폴더 없음: $dir" >&2; exit 1; }
n=$(ls "$dir"/*.json 2>/dev/null | wc -l)
[ "$n" -gt 0 ] || { echo "$dir 에 .json 이 없다" >&2; exit 1; }
if [ -z "${VAULT_TOKEN:-}" ]; then read -rsp "관리자 토큰 (입력은 보이지 않음): " VAULT_TOKEN; echo; fi
export VAULT_TOKEN
dc() { docker compose -f compose.yaml "$@"; }

dc exec -T -e VAULT_TOKEN vault sh -eu -c '
  if vault secrets list -format=json | grep -q "\"appconfig/\""; then echo "[appconfig] 마운트 이미 있음"
  else vault secrets enable -path=appconfig -version=2 kv >/dev/null; echo "[appconfig] appconfig/ (KV v2) 마운트"; fi
  printf "path \"appconfig/data/*\" { capabilities = [\"read\"] }\n" | vault policy write config-server-vault-only - >/dev/null
  echo "[appconfig] 정책 config-server-vault-only (appconfig/data/* 읽기만)"
  vault write auth/approle/role/config-server-vault token_policies=config-server-vault-only \
    token_ttl=1h token_max_ttl=24h secret_id_ttl=0 secret_id_num_uses=0 >/dev/null
  echo "[appconfig] AppRole config-server-vault (토큰 1h·최대 24h, secret-id 만료 없음)"
' </dev/null

ok=0
for f in "$dir"/*.json; do
  p="$(basename "$f" .json)"
  dc exec -T -e VAULT_TOKEN vault vault kv put -mount=appconfig "$p" - < "$f" >/dev/null
  ok=$((ok + 1))
done
# 확인: 경로마다 Vault 에서 다시 읽어 묶음 파일과 JSON 이 똑같은지(키·값·형). 값은 내지 않고 다른 경로 이름만
PY="$(command -v python || command -v python3 || command -v py)" || { echo "python 이 없어 확인 단계를 건너뜀" >&2; PY=""; }
bad=0
if [ -n "$PY" ]; then
  for f in "$dir"/*.json; do
    p="$(basename "$f" .json)"
    if ! dc exec -T -e VAULT_TOKEN vault vault kv get -mount=appconfig -format=json "$p" </dev/null \
        | "$PY" -X utf8 -c 'import json,sys; got=json.load(sys.stdin)["data"]["data"]; want=json.load(open(sys.argv[1],encoding="utf-8")); sys.exit(0 if got==want else 1)' "$(cygpath -w "$f" 2>/dev/null || echo "$f")"; then
      echo "[appconfig] 다름: $p" >&2; bad=$((bad + 1))
    fi
  done
  echo "[appconfig] 확인: $((n - bad))/$n 경로가 묶음과 같음"
fi
unset VAULT_TOKEN
echo "[appconfig] $ok/$n 경로 넣음 — 묶음 폴더는 지우세요(비밀 포함): rm -rf \"$dir\""
[ "$bad" -eq 0 ]
