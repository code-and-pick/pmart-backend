#!/usr/bin/env bash
# 네이티브 환경(PC 6·새 PC)의 비밀 정본을 암호화한 파일 하나로 만들어 구글 드라이브 링크로 받는다(2026-11-29 사용자).
#
#   bash deploy/vault/native-secrets.sh pack  [원본 폴더] [만들 파일]   # PC 1 — 암호 2번 입력. 기본 원본 deploy/lan/.secrets
#   bash deploy/vault/native-secrets.sh fetch <받을 폴더>               # 새 PC — 링크·암호를 저장 파일에서(없는 것만 숨김 입력)
#   bash deploy/vault/native-secrets.sh save                           # 그 PC 에서 한 번 — 링크·암호를 받아 실제로 풀어 본 뒤 저장
#
# - pack: 아래 목록의 파일만 tar 로 묶어 **평문 파일을 만들지 않고** openssl(AES-256, PBKDF2)로 바로 암호화한다.
#   만든 파일을 드라이브에 올리고 "링크가 있는 모든 사용자 — 뷰어". 값을 바꾸면 같은 파일에 "새 버전"으로 올리면 링크가 그대로다.
# - fetch: 내려받아 복호화 → 안의 해시 목록 대조 → 받을 폴더에 푼다. 이미 있는 다른 내용의 파일은 덮어쓰지 않는다.
# - 암호·링크·값은 화면·명령 인자·로그에 내지 않는다. 암호를 잊으면 파일을 열 수 없다(PC 1 원본에서 다시 pack).
# - 저장 파일(2026-11-30 사용자 "구글드라이브 링크, 묶음 암호도 같이" → "사용자 폴더 말고 C:\development\pmart-project\.pmart-vault"):
#   <pmart-project>/.pmart-vault/native-secrets-url·native-secrets-pass — vault.sh 의 unseal-keys·unseal-keys-url 과 같은 폴더
#   (한 줄씩, 본인만 읽기, 저장소 밖 — PMART_NATIVE_URL_FILE·PMART_NATIVE_PASS_FILE 로 바꿈). 있으면 fetch 가 묻지 않는다.
#   **둘 다 한 PC 에 있으면 그 PC 에 들어온 사람은 묶음을 풀 수 있다**(평문을 두는 것과 거의 같다 — 사용자가 받아들임). 지우면 다시 묻는다.
set -euo pipefail
# <pmart-project> = 이 스크립트(저장소 deploy/vault/)의 세 단계 위 — vault.sh 와 같은 계산. 저장소 밖에서 돌리면 PMART_NATIVE_*_FILE 로 준다
KEEP_DIR="$(cd "$(dirname "$0")/../../.." && pwd)/.pmart-vault"
URL_FILE="${PMART_NATIVE_URL_FILE:-$KEEP_DIR/native-secrets-url}"
PASS_FILE="${PMART_NATIVE_PASS_FILE:-$KEEP_DIR/native-secrets-pass}"

# 묶음에 넣는 파일(네이티브 up.sh 가 SECRETS_DIR 에서 읽는 것 + RAG). LAN 전용 비밀은 넣지 않는다
FILES=(toss-secret-key toss-client-key kakao-rest-api-key kakao-mobility-rest-api-key kakao-admin-key.txt
  kakao-rider-admin-key.txt octomo-api-key.txt 'pmart-123-firebase-adminsdk-*.json'
  rag-db-embedding-password rag-docs-github-token rag-docs-webhook-secret rag-docs-smee-url)
ITER=600000
MIN_PASS=12

die() { echo "$*" >&2; exit 1; }
# 터미널에서 숨김 입력. 시험용으로만 PMART_NATIVE_INPUT=stdin 이면 표준입력에서 한 줄
ask() {
  local v
  if [ "${PMART_NATIVE_INPUT:-}" = stdin ]; then IFS= read -r v || true
  else read -rsp "$1 (입력은 보이지 않음): " v </dev/tty; echo >&2; fi
  v="${v%$'\r'}"; [ -n "$v" ] || die "빈 값 — 중단"; printf '%s' "$v"
}
# 임시 폴더(평문이 들어갈 수 있다) — 어떻게 끝나든 지운다. 함수 안 local 이면 종료 trap 에서 안 보여 남는다
TMPD=""
trap '[ -z "$TMPD" ] || rm -rf "$TMPD"' EXIT
crypt() { PMART_PASS="$PASS" openssl enc "$@" -aes-256-cbc -pbkdf2 -iter "$ITER" -md sha256 -salt -pass env:PMART_PASS; }

pack() {
  local src="${1:-$(cd "$(dirname "$0")/../lan/.secrets" && pwd)}" out="${2:-pmart-native-secrets.enc}"
  [ -d "$src" ] || die "원본 폴더 없음: $src"
  local names=() missing=() pat f
  for pat in "${FILES[@]}"; do
    f="$(cd "$src" && compgen -G "$pat" | head -1 || true)"
    if [ -n "$f" ] && [ -s "$src/$f" ]; then names+=("$f"); else missing+=("$pat"); fi
  done
  [ ${#missing[@]} -eq 0 ] || die "원본에 없거나 빈 파일: ${missing[*]} — 중단"
  PASS="$(ask "새 암호(${MIN_PASS}자 이상)")"
  [ ${#PASS} -ge $MIN_PASS ] || die "암호가 ${MIN_PASS}자보다 짧다 — 중단"
  [ "$PASS" = "$(ask '같은 암호 다시')" ] || die "두 암호가 다르다 — 중단"
  TMPD="$(mktemp -d)"
  (cd "$src" && sha256sum "${names[@]}") > "$TMPD/SHA256SUMS"   # 해시 목록만 임시 파일(값은 아님)
  (umask 077; tar -cf - -C "$src" "${names[@]}" -C "$TMPD" SHA256SUMS | crypt -out "$out.tmp")
  mv -f "$out.tmp" "$out"
  echo "만듦: $out ($(wc -c < "$out") bytes, 파일 ${#names[@]}개)"
  printf '  %s\n' "${names[@]}"
  echo "다음: 드라이브에 올리고 공유 '링크가 있는 모든 사용자 — 뷰어' → 새 PC 에서 fetch"
}

# 공유 링크 → 내려받기 주소(잘못된 링크는 멈춘다 — 링크 글자는 내지 않는다)
download_url() {
  local url="$1" id
  case "$url" in
    */folders/*) die "폴더 링크다 — 파일을 우클릭해 링크를 복사한다(/file/d/) — 중단" ;;
    file://*) printf '%s' "$url" ;;  # 시험용
    https://drive.google.com/*)
      id="$(printf '%s' "$url" | sed -n -e 's#.*/file/d/\([A-Za-z0-9_-]*\).*#\1#p' -e 's#.*[?&]id=\([A-Za-z0-9_-]*\).*#\1#p' | head -1)"
      [ -n "$id" ] || die "파일 링크가 아니다 — 중단"
      printf '%s' "https://drive.google.com/uc?export=download&id=$id" ;;
    *) die "구글 드라이브 링크가 아니다 — 중단" ;;
  esac
}

# 내려받아 풀고 해시 대조 → $TMPD/out(평문 — 끝나면 지운다). 인자: 공유 링크(PASS 는 미리 정해 둔다)
open_bundle() {
  local url; url="$(download_url "$1")"
  TMPD="$(mktemp -d)"
  # 링크는 명령 인자에 두지 않는다 — curl 설정을 표준입력으로
  printf 'url = "%s"\n' "$url" | curl -fsSL -m 60 -K - -o "$TMPD/bundle.enc" || die "내려받기 실패(인터넷·공유 설정 확인)"
  [ "$(head -c 8 "$TMPD/bundle.enc")" = Salted__ ] || die "받은 것이 묶음 파일이 아니다(공유가 '제한됨'이면 로그인 화면이 받아진다) — 중단"
  mkdir "$TMPD/out"
  crypt -d -in "$TMPD/bundle.enc" 2>/dev/null | tar -xf - -C "$TMPD/out" 2>/dev/null || die "풀 수 없다 — 암호가 틀렸거나 파일이 깨졌다"
  (cd "$TMPD/out" && sha256sum --quiet -c SHA256SUMS) >/dev/null 2>&1 || die "해시 대조 실패 — 아무것도 저장하지 않음"
}

# 저장 파일 한 줄(끝 줄바꿈·CR 뺌). 없으면 빈 값
saved() { [ -s "$1" ] && head -1 "$1" | tr -d '\r\n' || true; }
keep() { # $1 파일 $2 값 — 본인만 읽기
  mkdir -p "$(dirname "$1")"
  (umask 077; printf '%s\n' "$2" > "$1.tmp") && mv -f "$1.tmp" "$1"
  chmod 600 "$1" 2>/dev/null || true
}

save() {
  local url
  url="$(ask '구글 드라이브 파일 링크')"
  PASS="$(ask '묶음 암호')"
  open_bundle "$url"   # 맞는 링크·암호인지 실제로 풀어 본다 — 틀리면 저장하지 않는다
  keep "$URL_FILE" "$url"; keep "$PASS_FILE" "$PASS"
  echo "저장: $URL_FILE · $PASS_FILE — 이제 fetch 는 묻지 않는다(묶음 $(ls "$TMPD/out" | grep -vc '^SHA256SUMS$')개 확인)"
  echo "주의: 두 파일이 있으면 이 PC 에 들어온 사람은 묶음을 풀 수 있다. 바꾸려면 save 를 다시, 끄려면 두 파일을 지운다"
}

fetch() {
  local dst="${1:?받을 폴더(예 D:/pmart-keys)}" url
  url="$(saved "$URL_FILE")"
  if [ -n "$url" ]; then echo "링크: $URL_FILE 에서" >&2; else url="$(ask '구글 드라이브 파일 링크')"; fi
  PASS="$(saved "$PASS_FILE")"
  if [ -n "$PASS" ]; then echo "암호: $PASS_FILE 에서" >&2; else PASS="$(ask '묶음 암호')"; fi
  open_bundle "$url"
  mkdir -p "$dst"
  local f n=0 same=0 skipped=()
  for f in "$TMPD/out"/*; do
    local b; b="$(basename "$f")"; [ "$b" = SHA256SUMS ] && continue
    if [ -e "$dst/$b" ]; then
      if cmp -s "$f" "$dst/$b"; then same=$((same + 1)); else skipped+=("$b"); fi
    else (umask 077; cp "$f" "$dst/$b"); n=$((n + 1)); fi
  done
  echo "받음: 새로 $n개 · 이미 같음 $same개 → $dst"
  [ ${#skipped[@]} -eq 0 ] || echo "다른 내용이 있어 덮어쓰지 않음(지우고 다시 받으면 바뀐다): ${skipped[*]}"
}

case "${1:-}" in
  pack) shift; pack "$@" ;;
  fetch) shift; fetch "$@" ;;
  save) shift; save ;;
  *) sed -n '2,16p' "$0"; exit 2 ;;
esac
