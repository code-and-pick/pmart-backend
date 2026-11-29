#!/usr/bin/env bash
# =============================================================================
# PC 1 에서 pc2 Vault 를 운영한다(2026-11-29 사용자: 운영 폴더 A — pc2 의 Vault 전용 폴더, 실행 방식 가 — ssh 로 pc2 vault.sh).
# Vault 서버는 pc2 그대로(데이터 볼륨 pmart-vault_data). PMart LAN 배포(render·lan.sh deploy)와는 합치지 않는다.
#
#   bash deploy/vault/vault-remote.sh status            상태(sealed·버전 — 인증 없는 /sys/health) + pc2 vault.sh status
#   bash deploy/vault/vault-remote.sh unseal            unseal 키를 숨김 입력으로 2개 받아 pc2 로(자동 unseal 키 파일이 없을 때)
#   bash deploy/vault/vault-remote.sh unseal-keys-save  자동 unseal(Eum 방식) 키 파일을 pc2 <pmart-project>/.pmart-vault/unseal-keys 에(키 2개)
#   bash deploy/vault/vault-remote.sh unseal-url-save   자동 unseal 키를 구글 드라이브 공유 링크에서 받게(링크 한 줄 — 로컬 키 파일보다 먼저)
#   bash deploy/vault/vault-remote.sh setup             관리자 토큰 숨김 입력 → vault.sh setup(정책·마운트·AppRole config-server·감사 로그)
#   bash deploy/vault/vault-remote.sh snapshot          관리자 토큰 → pc2 에 스냅샷 → PC 1 <pmart-project>/pmart-vault-backups/ 로 복사
#   bash deploy/vault/vault-remote.sh renew             갱신할 토큰(관리자·배포) 숨김 입력 → vault.sh renew
#   bash deploy/vault/vault-remote.sh deployer-token    관리자 토큰 → 새 배포 토큰을 PC 1 deploy/lan/.secrets/vault-deployer-token 으로(pc2 파일은 지움)
#   bash deploy/vault/vault-remote.sh generate-root     unseal 키 2개 → 새 루트 토큰을 PC 1 deploy/lan/.secrets/vault-root-token 에(화면에 안 냄)
#   bash deploy/vault/vault-remote.sh load-appconfig <pc2 묶음 폴더>   관리자 토큰 → appconfig-load.sh(Vault-only 시험 데이터)
#   bash deploy/vault/vault-remote.sh up                pc2 운영 폴더에서 vault.sh up(만들기·다시 만들기 — 다시 만들면 sealed → unseal)
#   bash deploy/vault/vault-remote.sh start|stop|restart  컨테이너만(docker start/stop/restart — 설정 그대로). 멈췄다 켜면 sealed → unseal
#   bash deploy/vault/vault-remote.sh logs              서버 로그 200줄
#   bash deploy/vault/vault-remote.sh audit [N]         감사 로그 마지막 N(기본 30)건 요약(시각·종류·경로·주체 — 값 없음)
#   bash deploy/vault/vault-remote.sh sync              pc2 운영 폴더를 origin/main 으로(추적 파일이 깨끗할 때만). 설정이 바뀌면 restart 필요
#
# 토큰·키 입력은 **PC 1 의 별도 터미널**에서(이 대화의 ! 명령으로 넣지 않는다 — 기록에 남는다). 값은 명령줄·로그·파일에 두지 않고
# ssh 표준입력으로만 pc2 remote.sh → vault.sh 숨김 입력에 넘긴다.
# =============================================================================
set -euo pipefail
cd "$(dirname "$0")/../.."
HOST="${PMART_VAULT_SSH:-pmart-pc2}"
OPS="${PMART_VAULT_OPS:-C:/development/pmart-project/pmart-vault-ops}"   # pc2 Vault 운영 폴더(main 전용 worktree, 분리 HEAD)
BASH_EXE='C:\Program Files\Git\bin\bash.exe'
VAULT_URI="${PMART_VAULT_URI:-https://192.168.0.34:8200}"
CA=deploy/lan/tls/pmart-lan-root-ca.crt
CONTAINER=pmart-vault-vault-1
BACKUPS="$(cd .. && pwd)/pmart-vault-backups"

ps_r() { ssh -o BatchMode=yes -o ConnectTimeout=15 "$HOST" "$1" 2>/dev/null | tr -d '\r'; }
# pc2 의 스크립트를 부른다. 이 함수의 표준입력이 그대로 pc2 remote.sh 의 표준입력이 된다
vrun() { ssh -o BatchMode=yes -o ConnectTimeout=15 "$HOST" "\$input | & '$BASH_EXE' $OPS/deploy/vault/remote.sh $*" 2> >(grep -av 'post-quantum\|store now\|upgraded\|openssh.com' >&2) | tr -d '\r'; }
ask() { local v; read -rsp "$1 (입력은 보이지 않음): " v </dev/tty; echo >&2; [ -n "$v" ] || { echo "빈 값 — 중단" >&2; exit 1; }; printf '%s' "$v"; }
health() {
  curl -s -m 5 --cacert "$CA" --ssl-revoke-best-effort "$VAULT_URI/v1/sys/health?standbyok=true&sealedcode=200&uninitcode=200" \
    | python -c "import json,sys; d=json.load(sys.stdin); print(('sealed' if d['sealed'] else 'unsealed'), 'initialized' if d['initialized'] else 'NOT initialized', d['version'])" 2>/dev/null \
    || echo "응답 없음($VAULT_URI)"
}
ops_ready() { [ "$(ps_r "Test-Path '$OPS/deploy/vault/remote.sh'")" = True ] || { echo "pc2 운영 폴더 없음: $OPS — README 의 'PC 1 운영' 절(운영 폴더 만들기) 먼저" >&2; exit 1; }; }

cmd="${1:-}"; shift || true
case "$cmd" in
  status)
    echo "Vault(pc2): $(health)"
    echo "컨테이너(pc2): $(ps_r "docker ps -a --filter name=$CONTAINER --format '{{.Status}}'")"
    # PowerShell 5.1 은 명령줄 안의 큰따옴표를 지우므로 라벨은 json 으로 받아 여기서 꺼낸다
    echo "운영 폴더(pc2): $(ps_r "docker inspect --format '{{json .Config.Labels}}' $CONTAINER" | python -c "import json,sys; print(json.load(sys.stdin).get('com.docker.compose.project.working_dir','?'))" 2>/dev/null)"
    ;;
  unseal)
    ops_ready
    k1="$(ask 'unseal 키 1/2')"; k2="$(ask 'unseal 키 2/2')"
    printf '%s\n%s\n' "$k1" "$k2" | vrun vault.sh unseal; unset k1 k2
    echo "Vault(pc2): $(health)"
    ;;
  unseal-keys-save)
    # 자동 unseal(Eum 방식) 키 파일을 pc2 <pmart-project>/.pmart-vault/unseal-keys 에 저장(키 2개 — 3번째는 구글 드라이브에만)
    ops_ready
    k1="$(ask 'unseal 키 1/2')"; k2="$(ask 'unseal 키 2/2')"
    printf '%s\n%s\n' "$k1" "$k2" | vrun vault.sh unseal-keys-save; unset k1 k2
    ;;
  unseal-url-save)
    # 자동 unseal 키를 구글 드라이브 공유 링크에서 받게 — pc2 <pmart-project>/.pmart-vault/unseal-keys-url 에 링크 한 줄(2026-11-29 사용자)
    ops_ready
    u="$(ask '구글 드라이브 공유 링크')"
    # pc2 로 보내기 전에 여기서도 거른다(pc2 운영 폴더를 sync 하기 전에도 동작). 폴더 링크는 시작 스크립트가 못 받는다
    case "$u" in */folders/*) unset u; echo "폴더 링크다 — 폴더 안의 키 파일 링크(/file/d/)를 넣는다 — 저장하지 않음" >&2; exit 1 ;; esac
    printf '%s\n' "$u" | vrun vault.sh unseal-url-save; unset u
    ;;
  snapshot-url-save)
    # 복원에 쓸 스냅샷의 구글 드라이브 **파일** 링크를 PC 1 deploy/lan/.secrets/vault-snapshot-url 에(git 제외). 값은 화면에 내지 않는다
    u="$(ask '스냅샷 파일의 구글 드라이브 링크')"
    case "$u" in
      */folders/*) unset u; echo "폴더 링크다 — 파일을 우클릭해 링크를 복사한다(/file/d/) — 저장하지 않음" >&2; exit 1 ;;
      https://drive.google.com/*/d/*|https://drive.google.com/*id=*) ;;
      *) unset u; echo "구글 드라이브 파일 링크가 아니다 — 저장하지 않음" >&2; exit 1 ;;
    esac
    (umask 077; printf '%s\n' "$u" > deploy/lan/.secrets/vault-snapshot-url); unset u
    echo "저장: deploy/lan/.secrets/vault-snapshot-url ($(wc -c < deploy/lan/.secrets/vault-snapshot-url) bytes)"
    ;;
  setup|renew)
    ops_ready
    t="$(ask "$([ "$cmd" = renew ] && echo '갱신할 토큰' || echo '관리자 토큰')")"
    printf '%s\n' "$t" | vrun vault.sh "$cmd"; unset t
    ;;
  snapshot)
    ops_ready
    t="$(ask '관리자 토큰')"
    out="$(printf '%s\n' "$t" | vrun vault.sh snapshot)"; unset t
    echo "$out"
    # Git Bash 경로(/c/…)를 scp 가 아는 C:/… 로
    f="$(sed -n 's/.*스냅샷: \(.*\.snap\).*/\1/p' <<<"$out" | head -1 | sed -E 's#^/([a-zA-Z])/#\1:/#')"
    [ -n "$f" ] || { echo "스냅샷 파일 이름을 못 찾음 — pc2 에서 확인" >&2; exit 1; }
    mkdir -p "$BACKUPS"
    scp -q -o BatchMode=yes "$HOST:${f}" "$BACKUPS/" && echo "PC 1 사본: $BACKUPS/$(basename "$f") ($(wc -c < "$BACKUPS/$(basename "$f")") bytes) — unseal 키와 다른 곳에 보관"
    ;;
  deployer-token)
    ops_ready
    t="$(ask '관리자 토큰')"
    printf '%s\n' "$t" | vrun vault.sh deployer-token >/dev/null; unset t
    dst=deploy/lan/.secrets/vault-deployer-token
    [ -f "$dst" ] && cp -p "$dst" "$dst.bak-$(date +%Y%m%d-%H%M%S)"
    (umask 077; scp -q -o BatchMode=yes "$HOST:$OPS/deploy/vault/.init/deployer-token.txt" "$dst")
    ps_r "Remove-Item -Force '$OPS/deploy/vault/.init/deployer-token.txt'"
    echo "배포 토큰: $dst ($(wc -c < "$dst") bytes, 이전 것은 .bak-*) — pc2 파일은 지움"
    ;;
  generate-root)
    # 새 루트 토큰 — PC 1 에서 Vault API 를 직접 부른다(pc2 파일은 바꾸지 않는다). 결과는 파일에만, 화면에 내지 않는다
    out=deploy/lan/.secrets/vault-root-token
    mkdir -p "$(dirname "$out")"
    k1="$(ask 'unseal 키 1/2')"; k2="$(ask 'unseal 키 2/2')"
    printf '%s\n%s\n' "$k1" "$k2" | python -X utf8 deploy/vault/generate_root.py "$VAULT_URI" "$CA" "$out"; unset k1 k2
    ;;
  load-appconfig)
    ops_ready
    dir="${1:?pc2 의 묶음 폴더 — 절대 경로(예 C:/Users/<pc2 사용자>/pmart-appconfig/appconfig-bundle — ~ 는 펼쳐지지 않는다)}"
    t="$(ask '관리자 토큰')"
    printf '%s\n' "$t" | vrun appconfig-load.sh "$dir"; unset t
    ;;
  up)
    ops_ready
    vrun vault.sh up </dev/null
    echo "Vault(pc2): $(health) — sealed 면: bash deploy/vault/vault-remote.sh unseal"
    ;;
  start|stop|restart)
    ps_r "docker $cmd $CONTAINER" >/dev/null
    echo "컨테이너(pc2) $cmd → Vault: $(health)$([ "$cmd" != stop ] && echo ' — sealed 면 unseal')"
    ;;
  logs) ps_r "docker logs --tail 200 $CONTAINER" ;;
  audit)
    n="${1:-30}"
    ps_r "docker exec $CONTAINER tail -n $n /vault/logs/audit.log" | python -X utf8 -c "
import json,sys
for l in sys.stdin:
    try: e=json.loads(l)
    except Exception: continue
    a=e.get('auth') or {}; r=e.get('request') or {}
    print(e.get('time','')[:19], e.get('type','')[:4], r.get('operation',''), r.get('path',''), a.get('display_name',''), r.get('remote_address',''), (e.get('error') or '')[:60])
"
    ;;
  sync)
    ops_ready
    ps_r "cd '$OPS'; if (git status --porcelain --untracked-files=no) { 'pc2 운영 폴더에 추적 파일 변경이 있다 — 중단'; exit 1 }; git fetch -q origin; git checkout -q --detach origin/main; git log --oneline -1"
    echo "설정(config/·compose.yaml)이 바뀌었으면: restart → unseal. 정책만 바뀌었으면: setup"
    ;;
  *) sed -n '2,24p' "$0"; exit 2 ;;
esac
