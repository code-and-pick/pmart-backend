#!/bin/sh
# Vault 컨테이너 시작 스크립트 — 자동 unseal. 공식 이미지의 원래 시작 스크립트(docker-entrypoint.sh)로 서버를 띄운 뒤,
# 키를 얻을 수 있으면 **컨테이너가 시작될 때마다** 스스로 푼다(pc2 재부팅·docker restart·stop→start·up 모두).
#
# 키를 얻는 곳(앞의 것이 있으면 그것) — 둘 다 호스트 <pmart-project>/.pmart-vault/ → 컨테이너 /vault/unseal(읽기 전용):
#   1. unseal-keys-url : **구글 드라이브 공유 링크 한 줄**(2026-11-29 사용자 "unseal 키를 로컬 말고 구글드라이브 링크로").
#      시작할 때 그 링크에서 키 파일을 내려받아 **메모리에서만** 쓴다(디스크에 저장하지 않는다). 공유 설정은 "링크가 있는 모든 사용자".
#      링크 형식: https://drive.google.com/file/d/<ID>/view… · …open?id=<ID> · …uc?id=<ID> — 직접 내려받기 주소로 바꿔 받는다.
#   2. unseal-keys     : 로컬 키 파일(한 줄에 키 하나) — 링크 파일이 없을 때(Eum 방식).
# 내려받은 내용에서 unseal 키(base64 44자)를 찾아 쓴다 — 키만 든 텍스트든 init 결과 JSON 이든 된다(root 토큰 hvs.… 은 무시).
# 둘 다 없거나 실패하면 sealed 그대로(손으로: vault-remote.sh unseal). 키는 명령줄 인자로 넘기지 않는다(`vault write sys/unseal -` 표준입력).
# 키·링크·응답은 로그에 남기지 않는다(로그에는 결과 한 줄만).
URLF=/vault/unseal/unseal-keys-url
KEYS=/vault/unseal/unseal-keys

docker-entrypoint.sh "$@" &
pid=$!
trap 'kill -TERM "$pid" 2>/dev/null' TERM INT

# 공유 링크 → 직접 내려받기 주소
direct_url() {
  id=$(printf '%s' "$1" | sed -n -e 's#.*/file/d/\([A-Za-z0-9_-]*\).*#\1#p' -e 's#.*[?&]id=\([A-Za-z0-9_-]*\).*#\1#p' | head -1)
  if [ -n "$id" ]; then echo "https://drive.google.com/uc?export=download&id=$id"; else echo "$1"; fi
}

# 키 목록(한 줄에 하나)을 표준출력으로 — 링크 우선, 없으면 로컬 파일
keys() {
  if [ -r "$URLF" ]; then
    u=$(head -1 "$URLF" | tr -d '\r\t ')
    # unseal 키 b64 는 44자(33바이트 — 끝에 = 없음). base64 글자 밖에서 잘라 정확히 44자인 것만(hex 키 66자·root 토큰 hvs.… 는 빠진다)
    [ -n "$u" ] && wget -q -T 20 -O - "$(direct_url "$u")" 2>/dev/null | tr -c 'A-Za-z0-9+/=' '\n' | awk 'length($0) == 44 && !s[$0]++'
  elif [ -r "$KEYS" ]; then
    tr -d '\r\t ' < "$KEYS" | grep -v '^$'
  fi
}

if [ -r "$URLF" ] || [ -r "$KEYS" ]; then
  src=$([ -r "$URLF" ] && echo "구글 드라이브 링크" || echo "로컬 키 파일")
  n=0; tries=0
  while [ "$n" -lt 90 ]; do                                         # 서버·네트워크가 뜨기를 기다림(최대 3분)
    vault status >/dev/null 2>&1; rc=$?
    if [ "$rc" -eq 0 ]; then break; fi                              # 이미 풀림
    if [ "$rc" -eq 2 ] && vault status -format=json 2>/dev/null | grep -q '"initialized": true'; then
      got=0
      for k in $(keys); do
        got=$((got + 1))
        printf '{"key":"%s"}' "$k" | vault write -format=json sys/unseal - >/dev/null 2>&1
        vault status >/dev/null 2>&1 && break
      done
      k=""
      if vault status >/dev/null 2>&1; then echo "[auto-unseal] unsealed ($src)"; break; fi
      tries=$((tries + 1))
      [ $(((tries - 1) % 15)) -eq 0 ] || { vault write sys/unseal reset=true >/dev/null 2>&1; n=$((n + 1)); sleep 2; continue; }   # 첫 실패와 그 뒤 30초에 한 번만 로그
      if [ "$got" -eq 0 ]; then echo "[auto-unseal] 키를 못 받음($src) — 다시 시도"; else echo "[auto-unseal] 키 $got 개로 풀리지 않음($src) — 다시 시도"; fi
      vault write sys/unseal reset=true >/dev/null 2>&1               # 중간 진행분을 지우고 다시
    fi
    n=$((n + 1)); sleep 2
  done
  vault status >/dev/null 2>&1 || echo "[auto-unseal] 실패 — 손으로: vault-remote.sh unseal"
else
  echo "[auto-unseal] 링크·키 파일 없음(/vault/unseal) — 손으로 unseal"
fi

wait "$pid"; rc=$?
wait "$pid" 2>/dev/null                                             # TERM 으로 첫 wait 가 끝났을 때 서버 종료까지
exit "$rc"
