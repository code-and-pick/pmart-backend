#!/bin/sh
# Vault 컨테이너 시작 스크립트 — Eum 방식 자동 unseal(2026-11-29 사용자 "eum 방식으로 해").
# 공식 이미지의 원래 시작 스크립트(docker-entrypoint.sh)로 서버를 띄운 뒤, 키 파일이 있으면 **컨테이너가 시작될 때마다** 스스로 푼다
# (pc2 재부팅·docker restart·stop→start·up 모두).
#
# 키 파일: 컨테이너 /vault/unseal/unseal-keys (호스트 <pmart-project>/.pmart-vault/unseal-keys — pc2 C:/development/pmart-project/.pmart-vault/unseal-keys, 읽기 전용).
#   한 줄에 unseal 키 하나, **2개**(해제 기준 2개 — 3번째는 관리자 구글 드라이브에만). Eum 과 달리 데이터 볼륨(/vault/file)에 두지 않는다.
#   파일이 없으면 자동 unseal 을 건너뛴다(손으로: vault-remote.sh unseal).
# 키는 명령줄 인자로 넘기지 않는다(프로세스 목록에 보이지 않게) — `vault write sys/unseal -` 에 표준입력 JSON 으로. 키·응답은 로그에 남기지 않는다.
KEYS=/vault/unseal/unseal-keys

docker-entrypoint.sh "$@" &
pid=$!
trap 'kill -TERM "$pid" 2>/dev/null' TERM INT

if [ -r "$KEYS" ]; then
  n=0
  while [ "$n" -lt 90 ]; do
    vault status >/dev/null 2>&1; rc=$?
    if [ "$rc" -eq 0 ]; then break; fi                              # 이미 풀림
    if [ "$rc" -eq 2 ] && vault status -format=json 2>/dev/null | grep -q '"initialized": true'; then
      while IFS= read -r k || [ -n "$k" ]; do
        k=$(printf '%s' "$k" | tr -d '\r\t ')
        [ -n "$k" ] || continue
        printf '{"key":"%s"}' "$k" | vault write -format=json sys/unseal - >/dev/null 2>&1
        vault status >/dev/null 2>&1 && break
      done < "$KEYS"
      k=""
      if vault status >/dev/null 2>&1; then echo "[auto-unseal] unsealed"; else echo "[auto-unseal] 실패 — 키 파일 확인(손으로: vault-remote.sh unseal)"; fi
      break
    fi
    n=$((n + 1)); sleep 2                                           # 서버가 뜨기를 기다림(최대 3분)
  done
else
  echo "[auto-unseal] 키 파일 없음($KEYS) — 손으로 unseal"
fi

wait "$pid"; rc=$?
wait "$pid" 2>/dev/null                                             # TERM 으로 첫 wait 가 끝났을 때 서버 종료까지
exit "$rc"
