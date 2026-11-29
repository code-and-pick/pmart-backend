#!/usr/bin/env bash
# config-server Vault-only 시험 서버(2026-11-29) — pc4 에 config-server 를 하나 더(:8889, 프로필 vault 만, Vault appconfig/).
# 지금 config-server(:8888, Git + Vault)와 서비스는 건드리지 않는다. compose 밖 컨테이너 pmart-cs-vault-test(네트워크 pmart-lan_default).
#
#   bash deploy/lan/checks/appconfig/cs_vault_test.sh up      # secret-id 새로 발급(루트 토큰 파일) → pc4 에 띄움
#   bash deploy/lan/checks/appconfig/cs_vault_test.sh status
#   bash deploy/lan/checks/appconfig/cs_vault_test.sh down    # 컨테이너·pc4 비밀 폴더 지움
#
# 이미지는 지금 compose 의 config-server 와 같은 digest. 비밀(config Basic 비밀번호·role-id·secret-id)은 pc4 의
# %USERPROFILE%\pmart-cs-vault-test\secrets 파일로만(configtree) — 명령줄·로그에 두지 않는다.
set -euo pipefail
cd "$(dirname "$0")/../../../.."
LAN=deploy/lan
SECRETS=$LAN/.secrets
HOST=pmart-pc4
NAME=pmart-cs-vault-test
PORT=8889
VAULT_URI="${PMART_VAULT_URI:-https://192.168.0.34:8200}"
CA=$LAN/tls/pmart-lan-root-ca.crt
ROLE=config-server-vault
r() { ssh -o BatchMode=yes -o ConnectTimeout=15 "$HOST" "$@" 2>/dev/null; }

case "${1:-}" in
  up)
    img="$(awk '/^  config-server:/{f=1} f && /image:/{print $2; exit}' $LAN/build/pc4/compose.yml)"
    [ -n "$img" ] || { echo "pc4 compose 에서 config-server 이미지를 못 찾음(render 먼저)" >&2; exit 1; }
    tok="$(sed -e '1s/^\xEF\xBB\xBF//' "$SECRETS/vault-root-token" | tr -d '\r\n\t ')"   # ADR-0102
    api() { printf 'X-Vault-Token: %s\n' "$tok" | curl -sf --cacert "$CA" --ssl-revoke-best-effort -H @- -X "$1" "$VAULT_URI/v1/$2"; }
    rid="$(api GET auth/approle/role/$ROLE/role-id | grep -o '"role_id":"[^"]*"' | cut -d'"' -f4)"
    sid="$(api POST auth/approle/role/$ROLE/secret-id | grep -o '"secret_id":"[^"]*"' | cut -d'"' -f4)"
    unset tok
    [ -n "$rid" ] && [ -n "$sid" ] || { echo "AppRole $ROLE 이 없거나 배포 토큰 거부 — pc2 deploy/vault/appconfig-load.sh 먼저" >&2; exit 1; }
    tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
    mkdir -p "$tmp/secrets"
    tr -d '\r\n' < "$SECRETS/config-password" > "$tmp/secrets/spring.security.user.password"
    printf '%s' "$rid" > "$tmp/secrets/spring.cloud.config.server.vault.app-role.role-id"
    printf '%s' "$sid" > "$tmp/secrets/spring.cloud.config.server.vault.app-role.secret-id"
    unset sid
    cp "$CA" "$tmp/ca.pem"
    r "docker rm -f $NAME" >/dev/null || true
    r 'Remove-Item -Recurse -Force $env:USERPROFILE\pmart-cs-vault-test -ErrorAction SilentlyContinue; New-Item -ItemType Directory -Force $env:USERPROFILE\pmart-cs-vault-test | Out-Null'
    scp -q -o BatchMode=yes -r "$tmp/secrets" "$tmp/ca.pem" "$HOST:pmart-cs-vault-test/"
    vh="${VAULT_URI#*://}"; vh="${vh%%/*}"
    r "docker run -d --name $NAME --network pmart-lan_default -p $PORT:8888 --memory 768m --restart no \
      -v \"\$env:USERPROFILE\\pmart-cs-vault-test\\secrets:/run/secrets/config-server:ro\" \
      -v \"\$env:USERPROFILE\\pmart-cs-vault-test\\ca.pem:/etc/pmart-vault/ca.pem:ro\" \
      -e SPRING_PROFILES_ACTIVE=vault \
      -e SPRING_CLOUD_CONFIG_SERVER_VAULT_BACKEND=appconfig \
      -e SPRING_CLOUD_CONFIG_SERVER_GIT_IGNORE_LOCAL_SSH_SETTINGS=false \
      -e PMART_VAULT_HOST=${vh%%:*} -e PMART_VAULT_PORT=${vh##*:} \
      $img" >/dev/null
    echo "$NAME: pc4 :$PORT 기동 요청 ($img) — 'status' 로 확인"
    ;;
  status)
    r "docker ps -a --filter name=$NAME --format '{{.Names}} {{.Status}}'"
    ip="$(awk '$1=="pc4"{print $2}' $LAN/placement.conf)"
    echo "health: $(curl -s -m 5 -o /dev/null -w '%{http_code}' "http://$ip:$PORT/actuator/health")"
    ;;
  down)
    r "docker rm -f $NAME" >/dev/null || true
    r 'Remove-Item -Recurse -Force $env:USERPROFILE\pmart-cs-vault-test -ErrorAction SilentlyContinue'
    echo "$NAME 지움(pc4 비밀 폴더 포함)"
    ;;
  *) echo "사용법: $0 up|status|down" >&2; exit 1 ;;
esac
