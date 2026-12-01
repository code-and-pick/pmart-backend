#!/usr/bin/env bash
# 검색 ES(es-search) 역할·계정 만들기 — docs/rag/planning/2026-11-30-es-search-auth-tls-plan.md §4. PC 1 에서 전환 때 한 번(다시 돌려도 같은 결과:
# 역할·계정을 PUT 으로 덮어쓰고 비밀번호를 .secrets 값으로 맞춘다). 기본 관리자 elastic 은 이 스크립트만 쓴다(서비스·작업은 쓰지 않음).
#   bash deploy/lan/elastic/es-security.sh            # 만들기·맞추기
#   bash deploy/lan/elastic/es-security.sh --check    # 계정마다 로그인(_security/_authenticate)만 확인
# 비밀번호: deploy/lan/.secrets/es-search-<키>-password(init-secrets.sh 가 만든다). 화면·명령줄·로그에 내지 않는다 —
# 계정은 권한을 막은 임시 curl 설정 파일(.secrets 아래, 끝나면 지움), 비밀번호가 든 본문은 표준입력으로.
# 업무 투영 색인(ADR-0103 — 2026-11-30 주문 order-search): 쓰기 역할 pmart_search_projection(search-service 안 투영 전용 계정 — 상품 검색 계정과 분리).
#   es-init 이 search-service 의 색인 정의를 모두 만들므로 pmart_es_init 에도 order-search* 를 준다(빠지면 es-init 403 → Logstash 가 뜨지 않는다).
set -euo pipefail
cd "$(dirname "$0")/../../.."
LAN=deploy/lan
SECRETS="${PMART_ES_SECRETS_DIR:-$LAN/.secrets}"      # 시험 때만 바꾼다(로컬 리허설)
CA="${PMART_ES_CA_FILE:-$LAN/tls/pmart-lan-root-ca.crt}"
EPC_IP="$(sed -e 's/#.*//' "$LAN/placement.conf" | sed -e ':a' -e '/\\$/N; s/\\\n//; ta' | tr -s ' \t' ' ' \
          | awk '{ for (i = 4; i <= NF; i++) if ($i == "es-search") { print $2; exit } }')"
[ -n "$EPC_IP" ] || { echo "placement.conf 에서 es-search PC 를 못 찾음" >&2; exit 1; }
ES="${PMART_ES_SEARCH_URL:-https://$EPC_IP:9200}"
[ -f "$CA" ] || { echo "LAN 루트 CA 없음: $CA" >&2; exit 1; }

TMP="$(mktemp -d "$SECRETS/.es-security.XXXXXX")"; chmod 700 "$TMP"
trap 'rm -rf "$TMP"' EXIT

pw() { [ -f "$SECRETS/es-search-$1-password" ] || { echo "비밀번호 파일 없음: es-search-$1-password — init-secrets.sh 먼저" >&2; exit 1; }
       tr -d '\r\n' < "$SECRETS/es-search-$1-password"; }
auth() { # $1 계정 $2 비밀번호 키 → 그 계정의 curl 설정 파일 경로
  local f="$TMP/$1.curlrc"
  [ -f "$f" ] || { (umask 077; printf 'user = "%s:%s"\n' "$1" "$(pw "$2")" > "$f"); }
  echo "$f"
}
# 계정·키·curl 인자 → 본문 + 마지막 줄 HTTP 코드
call() { local f; f="$(auth "$1" "$2")"; shift 2
         curl -s -K "$f" --cacert "$CA" --ssl-revoke-best-effort -H 'Content-Type: application/json' -w '\n%{http_code}' "$@"; }
ok() { local out="$1" what="$2" code="${1##*$'\n'}"
       case "$code" in 2??) echo "$what" ;; *) echo "실패 $code: $what — $(head -c 300 <<<"${out%$'\n'*}")" >&2; exit 1 ;; esac; }

role() { ok "$(call elastic elastic -X PUT "$ES/_security/role/$1" --data-binary "$2")" "역할 $1"; }
user() { # $1 계정 $2 비밀번호 키 $3 역할(JSON 배열) — 비밀번호가 든 본문은 표준입력으로
  ok "$(printf '{"password":"%s","roles":%s}' "$(pw "$2")" "$3" | call elastic elastic -X PUT "$ES/_security/user/$1" --data-binary @-)" "계정 $1"
}

USERS="search-service:pmart-search-service search-projection:pmart-search-projection logstash:pmart-logstash-search chunking:pmart-chunking embedding:pmart-embedding rag-query:pmart-rag-query rag-orders:pmart-rag-orders rag-product:pmart-rag-product monitor:pmart-es-monitor init:pmart-es-init ops-read:pmart-ops-read"

if [ "${1:-}" = --check ]; then
  bad=0
  for x in $USERS; do
    out="$(call "${x#*:}" "${x%%:*}" "$ES/_security/_authenticate")"; code="${out##*$'\n'}"
    echo "${x#*:}: $code"; [ "$code" = 200 ] || bad=1
  done
  exit $bad
fi

# 역할(보안 준비안 §4 — 2026-11-30 SecuredElasticsearchIT 로 확인: 읽기만으로는 _analyze 403, 시작 때 색인 확인은 view_index_metadata)
# 2026-11-30 상품 검색 ES First(사용자 "진행해줘"): 사본 모드 — 카테고리 사본 search-categories 읽기(sku-availability 는 sku-* 로 이미)
role pmart_search_service '{"cluster":["manage_search_synonyms"],"indices":[
  {"names":["products*","sku-*","search-categories*"],"privileges":["read","view_index_metadata"]},
  {"names":["products*"],"privileges":["write"]},
  {"names":["search-log*","search-recent*","search-terms*","search-synonym-rules*"],"privileges":["read","write","delete","view_index_metadata"]}]}'
# 2026-12-01: 파이프라인의 http 필터가 같은 ES 를 읽고(가격·취급 _mget·_doc, 상품 _update_by_query) 새로 고친다(_refresh) — 읽기·maintenance.
# 보안 전환(2026-11-30) 뒤 http 필터에 계정·CA 가 빠져 상품·가격·취급 사건이 DLT 로 갔던 것을 고치면서 같이(render.sh)
role pmart_logstash_search '{"cluster":["monitor"],"indices":[
  {"names":["products*","sku-prices*","sku-discounts*","sku-handlings*"],"privileges":["read","write","view_index_metadata"]},
  {"names":["products*","sku-handlings*"],"privileges":["maintenance"]}]}'
role pmart_chunking '{"indices":[{"names":["rag-operator*","rag-customer*"],"privileges":["read","write","view_index_metadata"]}]}'
role pmart_rag_read '{"indices":[{"names":["rag-operator*","rag-customer*"],"privileges":["read","view_index_metadata"]}]}'
# 2026-11-30 E-1(사용자 "기존 계정에 읽기만 추가"): 주문 질문 — order-search* 읽기. 범위 필터는 rag-query 코드가 토큰 주체로 강제
role pmart_rag_query '{"indices":[{"names":["rag-operator*","rag-customer*"],"privileges":["read","view_index_metadata","indices:admin/analyze"]}]}'
# 2026-11-30 사용자 "주문읽기도 떼어내줘": 주문 읽기 전용(rag-query 주문 질문 — 범위 필터는 코드가 토큰으로). pmart_rag_query 에서는 order-search 읽기를 뺐다(옮긴 것 확인 뒤, 2026-11-30)
# 2026-12-01 지시서 1011 클레임 연결: 클레임 질문도 같은 계정(범위는 코드가 토큰으로) — claim-search* 읽기
role pmart_rag_orders '{"indices":[{"names":["order-search*","claim-search*"],"privileges":["read"]}]}'
# 상품 검색 전용(ADR-0103 상품 ES First — 단계 3 부터 씀, 공개 검색이라 주문·문서 인덱스는 없음): 상품·가격·할인·취급·동의어·사전 읽기, 검색 기록 쓰기
role pmart_rag_product '{"indices":[{"names":["products*","sku-*","search-synonym-rules*","search-terms*","search-categories*"],"privileges":["read","view_index_metadata"]},{"names":["search-log*","search-recent*"],"privileges":["read","write","delete","view_index_metadata"]}]}'
role pmart_es_monitor '{"cluster":["monitor"],"indices":[{"names":["*"],"privileges":["monitor"]}]}'
role pmart_es_init '{"cluster":["manage_search_synonyms"],"indices":[
  {"names":["products*","sku-*","search-*","rag-operator*","rag-customer*","order-search*","claim-search*"],"privileges":["create_index","manage","view_index_metadata"]}]}'
# 주문 검색 투영(읽고 → 적용 → 낙관적 잠금으로 쓰기라 read 도 필요). 고객 주문 문서라 ops-read 에는 주지 않는다
# 2026-11-30 상품 검색 ES First 단계 2(사용자 "추천대로"): 판매 가능 사본 sku-availability·카테고리 사본 search-categories 쓰기(옛 트리 판 지우기 = delete_by_query → read·write)
# 2026-12-01: 사본 색인 옛 판 지우기 전 새로 고침(_refresh) — maintenance(사본 두 개만)
role pmart_search_projection '{"indices":[{"names":["order-search*","claim-search*","sku-availability*","search-categories*"],"privileges":["read","write","view_index_metadata"]},{"names":["sku-availability*","search-categories*"],"privileges":["maintenance"]}]}'
role pmart_ops_read '{"cluster":["monitor"],"indices":[
  {"names":["products*","sku-*","search-*","rag-operator*","rag-customer*"],"privileges":["read","view_index_metadata","monitor"]}]}'

user pmart-search-service search-service '["pmart_search_service"]'
user pmart-search-projection search-projection '["pmart_search_projection"]'
user pmart-logstash-search logstash '["pmart_logstash_search"]'
user pmart-chunking chunking '["pmart_chunking"]'
user pmart-embedding embedding '["pmart_rag_read"]'
user pmart-rag-query rag-query '["pmart_rag_query"]'
user pmart-rag-orders rag-orders '["pmart_rag_orders"]'
user pmart-rag-product rag-product '["pmart_rag_product"]'
user pmart-es-monitor monitor '["pmart_es_monitor"]'
user pmart-es-init init '["pmart_es_init"]'
user pmart-ops-read ops-read '["pmart_ops_read"]'
echo "끝 — 확인: bash $LAN/elastic/es-security.sh --check"
