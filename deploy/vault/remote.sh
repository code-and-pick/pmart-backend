#!/usr/bin/env bash
# pc2(Vault 서버 PC)에서 돈다 — PC 1 의 deploy/vault/vault-remote.sh 가 ssh 로 부른다(2026-11-29 사용자: Vault 운영은 PC 1, 실행 방식 "가").
#
#   bash remote.sh <vault.sh|appconfig-load.sh> [인자…]   # 표준입력 = PC 1 에서 숨김 입력한 토큰·키(한 줄씩)
#
# pc2 의 ssh 기본 셸(PowerShell)은 표준입력 줄 끝에 CR 을 붙인다 — 그대로 넘기면 토큰·키가 한 글자 길어진다(2026-11-29 시험).
# 그래서 CR 을 지우고 같은 폴더의 스크립트에 넘긴다. 값은 화면·로그·파일에 남기지 않는다(받는 스크립트가 숨김 입력으로 읽는다).
# PowerShell 이 명령줄의 따옴표·백슬래시를 바꾸므로 이 파일로 따로 둔다(명령줄에 셸 코드를 넣지 않는다).
set -euo pipefail
cd "$(dirname "$0")"
s="${1:-}"; shift || true
case "$s" in
  vault.sh|appconfig-load.sh) ;;
  *) echo "remote.sh: 허용하지 않는 스크립트: '$s' (vault.sh·appconfig-load.sh 만)" >&2; exit 2 ;;
esac
tr -d '\r' | bash "./$s" "$@"
