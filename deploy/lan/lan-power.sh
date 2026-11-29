#!/usr/bin/env bash
# LAN PMart 컨테이너를 **의존 순서대로** 멈추거나(역순) 다시 켠다(정순). 삭제·다시 만들기는 하지 않는다(docker stop/start).
# 2026-11-29 사용자 "의존순서대로 해야지 … 스크립트 만들던가" → "반대도 넣어주고".
#
#   bash deploy/lan/lan-power.sh stop  [--dry-run]   # 감시(예약 작업) 끔 → 1 → 9 단계
#   bash deploy/lan/lan-power.sh start [--dry-run]   # 9 → 1 단계(단계마다 running·healthy 까지 기다림) → 감시 다시 켬
#
# 감시: PC 1 예약 작업 'PMart LAN Watch'(5분마다 watch.sh — 실패한 구성요소를 lan.sh restart 로 되살린다)가 켜져 있으면
#   멈춘 컨테이너를 장애로 보고 5~10분 안에 다시 켠다(2026-11-29 — docs/operations/2026-11-29-lan-stop-watch-restart-incident.md).
#   그래서 stop 은 **먼저** 감시를 끄고(작업은 지우지 않고 사용 안 함), start 는 **끝까지 켠 뒤** 감시를 다시 켠다.
#   --dry-run 은 감시도 건드리지 않는다. PMART_POWER_KEEP_WATCH=1 이면 감시를 건드리지 않는다.
#
# 단계마다 **전 PC** 를 함께(PC 별로 끝까지가 아니라) — 앞 단계가 모두 끝난 뒤 다음 단계:
#   1 입구·보조   api-gateway, *-web, api-docs, relay, connect(Debezium)·registrar, mail-provisioner, exporter, log-janitor,
#                 zipkin(저장소가 es-logs 라 6 뒤에 켜야 healthy — 2026-11-29 첫 start 에서 9 에 두어 멈춤)
#   2 업무 서비스 *-service(아래 3 제외), backoffice-bff
#   3 인증       auth-service, employee-auth-service, rider-auth-service
#   4 eureka-server
#   5 config-server            (start: /actuator/health 200 까지 기다림 — Vault 가 unsealed 여야 비밀을 준다)
#   6 중간 인프라 keycloak, roundcube, mailserver, ollama, kibana, logstash-*, es-*(검색·로그), s3
#   7 Kafka      kafka-1·2·3
#   8 저장소     redis, postgres, rag-pgvector (stop 은 정상 종료 시간 60초)
#   9 관측       log-shipper, host-disk, prometheus, alertmanager, grafana(멈출 때 마지막, 켤 때 처음)
# compose 프로젝트 pmart-lan 만. Vault(pmart-vault)·다른 프로젝트 컨테이너는 건드리지 않는다.
# start 는 한 번만 도는 컨테이너(restart: "no" — es-init-*, mail-accounts-init, RAG ingest 작업)를 켜지 않는다.
# 모르는 인자·단계를 모르는 이름이 있으면 **아무것도 하기 전에** 중단한다 — 새 구성요소는 아래 tier_of 에 넣는다.
set -euo pipefail
cd "$(dirname "$0")/../.."
LAN=deploy/lan
MODE="${1:-}"; [ "$MODE" = stop ] || [ "$MODE" = start ] || { echo "사용법: $0 stop|start [--dry-run]" >&2; exit 2; }
DRY=0
case "${2:-}" in "") ;; --dry-run) DRY=1 ;; *) echo "모르는 인자: $2 — 사용법: $0 stop|start [--dry-run]" >&2; exit 2 ;; esac
[ $# -le 2 ] || { echo "인자가 너무 많다: $* — 사용법: $0 stop|start [--dry-run]" >&2; exit 2; }
WAIT_SECS=${PMART_POWER_WAIT:-300}
WATCH_TASK="PMart LAN Watch"

tier_of() {
  case "$1" in
    api-gateway|*-web|api-docs|config-relay|docs-relay|connect|connector-registrar|mail-provisioner|*-ingest|es-exporter-*|kafka-exporter|log-janitor|zipkin) echo 1 ;;  # zipkin 은 저장소 es-logs(6) 뒤에
    auth-service|employee-auth-service|rider-auth-service) echo 3 ;;
    eureka-server) echo 4 ;;
    config-server) echo 5 ;;
    *-service|backoffice-bff) echo 2 ;;
    keycloak|roundcube|mailserver|mail-accounts-init|ollama|kibana|logstash-*|es-init-*|es-*|s3) echo 6 ;;
    kafka-*) echo 7 ;;
    redis|postgres|rag-pgvector) echo 8 ;;
    log-shipper|host-disk|prometheus|alertmanager|grafana) echo 9 ;;
    *) echo 0 ;;
  esac
}

watch_state() { powershell -NoProfile -Command "(Get-ScheduledTask -TaskName '$WATCH_TASK' -ErrorAction SilentlyContinue).State" 2>/dev/null | tr -d '\r'; }
watch_set() { # Enable|Disable — 작업은 지우지 않는다
  [ "${PMART_POWER_KEEP_WATCH:-0}" = 1 ] && { echo "감시: 그대로(PMART_POWER_KEEP_WATCH=1)"; return 0; }
  local before; before="$(watch_state)"
  [ -n "$before" ] || { echo "감시: 예약 작업 '$WATCH_TASK' 없음 — 건너뜀"; return 0; }
  powershell -NoProfile -Command "$1-ScheduledTask -TaskName '$WATCH_TASK' | Out-Null" >/dev/null 2>&1 \
    || { echo "감시: '$WATCH_TASK' $1 실패 — 작업 스케줄러에서 직접" >&2; return 1; }
  echo "감시: '$WATCH_TASK' $before → $(watch_state)"
}

declare -A HOST IP
while read -r pc ip host _; do
  [[ "$pc" =~ ^pc[0-9]+$ ]] && HOST[$pc]=$host && IP[$pc]=$ip
done < <(sed -e 's/#.*//' "$LAN/placement.conf")
PCS=$(printf '%s\n' "${!HOST[@]}" | sort)

on() { # PC 에서 docker 명령(pc1 = 이 PC). $(...) 는 원격 PowerShell 에서도 같은 뜻
  local pc=$1; shift
  if [ "${HOST[$pc]}" = pmart-pc1 ]; then eval "docker $*"; else ssh -o BatchMode=yes -o ConnectTimeout=15 "${HOST[$pc]}" "docker $*" 2>/dev/null | tr -d '\r'; fi
}
FILTER='--filter label=com.docker.compose.project=pmart-lan'
FMT="'{{.Name}} {{.HostConfig.RestartPolicy.Name}} {{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{end}}'"
inspect_all() { on "$1" "inspect -f $FMT \$(docker ps -aq $FILTER)" 2>/dev/null || true; }

# 감시를 먼저 끈다 — 목록을 만든 뒤 멈추는 사이에 감시가 되살리지 않게
[ "$MODE" = stop ] && [ $DRY = 0 ] && watch_set Disable

# 대상 고르기: stop = 실행 중(재시작 중 포함), start = 멈춘 것 중 restart 정책이 no 가 아닌 것
declare -A RUN
unknown=(); seen=0
for pc in $PCS; do
  while read -r name policy status _; do
    [ -n "$name" ] || continue
    seen=$((seen + 1))
    svc="${name#/pmart-lan-}"; svc="${svc%-[0-9]*}"
    if [ "$MODE" = stop ]; then [ "$status" = running ] || [ "$status" = restarting ] || continue
    else { [ "$status" = exited ] || [ "$status" = created ]; } && [ "$policy" != no ] || continue; fi
    t=$(tier_of "$svc")
    [ "$t" = 0 ] && { unknown+=("$pc:$svc"); continue; }
    RUN["$pc $t"]+=" ${name#/}"
  done < <(inspect_all "$pc")
done
[ "$seen" -gt 0 ] || { echo "컨테이너 목록을 하나도 못 읽음(접속·docker 확인) — 중단" >&2; exit 1; }
[ ${#unknown[@]} -eq 0 ] || { echo "단계를 모르는 컨테이너: ${unknown[*]} — lan-power.sh tier_of 에 넣고 다시" >&2; exit 1; }

wait_ready() { # 단계의 컨테이너가 모두 running(헬스체크가 있으면 healthy)이 될 때까지
  local t=$1 deadline=$((SECONDS + WAIT_SECS)) pc names notready
  while :; do
    notready=""
    for pc in $PCS; do
      names="${RUN["$pc $t"]:-}"; [ -n "$names" ] || continue
      while read -r name _ status health; do
        [ -n "$name" ] || continue
        { [ "$status" = running ] && { [ -z "$health" ] || [ "$health" = healthy ]; }; } || notready+=" $pc:${name#/pmart-lan-}($status${health:+/$health})"
      done < <(on "$pc" "inspect -f $FMT $names")
    done
    if [ "$t" = 5 ] && [ -z "$notready" ]; then
      for pc in $PCS; do
        [ -n "${RUN["$pc 5"]:-}" ] || continue
        [ "$(curl -s -m 5 -o /dev/null -w '%{http_code}' "http://${IP[$pc]}:8888/actuator/health")" = 200 ] || notready+=" $pc:config-server(health)"
      done
    fi
    [ -z "$notready" ] && return 0
    [ $SECONDS -lt $deadline ] || { echo "  ${WAIT_SECS}초 안에 준비 안 됨:$notready — 멈춤(감시는 꺼진 그대로 — 로그 확인 뒤 다시 start)" >&2; return 1; }
    sleep 5
  done
}

if [ "$MODE" = stop ]; then TIERS="1 2 3 4 5 6 7 8 9"; else TIERS="9 8 7 6 5 4 3 2 1"; fi
[ $DRY = 1 ] && echo "(dry-run — $MODE 할 것만 보인다. 감시는 그대로: $(watch_state))"
for t in $TIERS; do
  pids=(); line=""
  for pc in $PCS; do
    names="${RUN["$pc $t"]:-}"
    [ -n "$names" ] || continue
    line+=" $pc:[$(echo $names | sed -E 's/pmart-lan-//g; s/-[0-9]+( |$)/\1/g')]"
    [ $DRY = 1 ] && continue
    if [ "$MODE" = stop ]; then
      to=30; [ "$t" = 8 ] && to=60   # 저장소는 정상 종료(checkpoint) 시간을 더 준다
      on "$pc" "stop -t $to $names" >/dev/null & pids+=($!)
    else
      on "$pc" "start $names" >/dev/null & pids+=($!)
    fi
  done
  [ -n "$line" ] || continue
  echo "[$t]$line"
  for p in "${pids[@]}"; do wait "$p" || echo "  ($MODE 실패가 있음 — 끝의 상태를 확인)" >&2; done
  [ $DRY = 0 ] && [ "$MODE" = start ] && { wait_ready "$t" || exit 1; }
done

[ $DRY = 1 ] && exit 0
for pc in $PCS; do echo "$pc: 실행 중 $(on "$pc" "ps -q $FILTER" | grep -c . || true)"; done
[ "$MODE" = start ] && watch_set Enable
exit 0
