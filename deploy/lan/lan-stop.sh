#!/usr/bin/env bash
# LAN PMart 컨테이너를 **의존 순서의 역순으로** 멈춘다(삭제 아님 — docker stop). 2026-11-29 사용자 "의존순서대로 해야지".
#
#   bash deploy/lan/lan-stop.sh            # 전 PC(pc1~5)
#   bash deploy/lan/lan-stop.sh --dry-run  # 단계별로 무엇을 멈출지만
#
# 단계마다 **전 PC** 를 함께(PC 별로 끝까지가 아니라) — 앞 단계가 모두 멈춘 뒤 다음 단계:
#   1 입구·보조   api-gateway, *-web, api-docs, relay, connect(Debezium)·registrar, mail-provisioner, RAG ingest, exporter, log-janitor
#   2 업무 서비스 *-service(아래 3 제외), backoffice-bff
#   3 인증       auth-service, employee-auth-service, rider-auth-service
#   4 eureka-server
#   5 config-server
#   6 중간 인프라 keycloak, roundcube, mailserver, ollama, kibana, logstash-*, es-*(검색·로그), s3
#   7 Kafka      kafka-1·2·3
#   8 저장소     redis, postgres, rag-pgvector
#   9 관측       log-shipper, host-disk, zipkin, prometheus, alertmanager, grafana(마지막까지 로그·지표를 받게)
# compose 프로젝트 pmart-lan 만. Vault(pmart-vault)·다른 프로젝트 컨테이너는 건드리지 않는다.
# 모르는 이름이 있으면 멈추기 전에 중단한다(단계를 정하지 않은 채 멈추지 않게) — 새 구성요소는 아래 tier_of 에 넣는다.
set -euo pipefail
cd "$(dirname "$0")/../.."
LAN=deploy/lan
DRY=0; [ "${1:-}" = "--dry-run" ] && DRY=1

tier_of() {
  case "$1" in
    api-gateway|*-web|api-docs|config-relay|docs-relay|connect|connector-registrar|mail-provisioner|*-ingest|es-exporter-*|kafka-exporter|log-janitor) echo 1 ;;
    auth-service|employee-auth-service|rider-auth-service) echo 3 ;;
    eureka-server) echo 4 ;;
    config-server) echo 5 ;;
    *-service|backoffice-bff) echo 2 ;;
    keycloak|roundcube|mailserver|mail-accounts-init|ollama|kibana|logstash-*|es-init-*|es-*|s3) echo 6 ;;
    kafka-*) echo 7 ;;
    redis|postgres|rag-pgvector) echo 8 ;;
    log-shipper|host-disk|zipkin|prometheus|alertmanager|grafana) echo 9 ;;
    *) echo 0 ;;
  esac
}

declare -A HOST
while read -r pc ip host _; do
  [[ "$pc" =~ ^pc[0-9]+$ ]] && HOST[$pc]=$host
done < <(sed -e 's/#.*//' "$LAN/placement.conf")

FILTER='--filter label=com.docker.compose.project=pmart-lan'
on() { # PC 에서 docker 명령(pc1 = 이 PC)
  local pc=$1; shift
  if [ "${HOST[$pc]}" = pmart-pc1 ]; then eval "docker $*"; else ssh -o BatchMode=yes -o ConnectTimeout=15 "${HOST[$pc]}" "docker $*" 2>/dev/null | tr -d '\r'; fi
}

declare -A RUN  # "pc tier" → 서비스 이름들
unknown=()
for pc in $(printf '%s\n' "${!HOST[@]}" | sort); do
  while read -r svc; do
    [ -n "$svc" ] || continue
    t=$(tier_of "$svc")
    [ "$t" = 0 ] && unknown+=("$pc:$svc") && continue
    RUN["$pc $t"]+=" $svc"
  done < <(on "$pc" "ps $FILTER --format '{{.Label \"com.docker.compose.service\"}}'")
done
[ ${#unknown[@]} -eq 0 ] || { echo "단계를 모르는 컨테이너: ${unknown[*]} — lan-stop.sh tier_of 에 넣고 다시" >&2; exit 1; }

for t in 1 2 3 4 5 6 7 8 9; do
  pids=(); line=""
  for pc in $(printf '%s\n' "${!HOST[@]}" | sort); do
    svcs="${RUN["$pc $t"]:-}"
    [ -n "$svcs" ] || continue
    line+=" $pc:[${svcs# }]"
    names=$(for s in $svcs; do printf 'pmart-lan-%s-1 ' "$s"; done)
    # 저장소(postgres 등)는 정상 종료(checkpoint) 시간을 더 준다
    to=30; [ "$t" = 8 ] && to=60
    [ $DRY = 1 ] || { on "$pc" "stop -t $to $names" >/dev/null & pids+=($!); }
  done
  [ -n "$line" ] || continue
  echo "[$t]$line"
  for p in "${pids[@]}"; do wait "$p" || echo "  (멈추기 실패가 있음 — 아래 남은 것 확인)" >&2; done
done

[ $DRY = 1 ] && exit 0
left=0
for pc in $(printf '%s\n' "${!HOST[@]}" | sort); do
  n=$(on "$pc" "ps -q $FILTER" | grep -c . || true)
  echo "$pc: 실행 중 $n"; left=$((left + n))
done
[ "$left" -eq 0 ] && echo "모두 멈춤(삭제 안 함 — 다시 켜기: lan.sh deploy 또는 PC 에서 docker compose start)"
