# 검색 ES(es-search) 인증·역할·HTTPS 준비안

- 작성: Claude(PC 1 백엔드 세션), 2026-11-30 — 사용자 결정 "기존 검색 ES 에 인증과 역할 관리를 적용하는 A안 + HTTP TLS + 민감정보 최소화"(지시서 v3 단계 C 전 선행)
- 결정(2026-11-30 사용자 "정하실 것은 추천안으로 두고 시작"): E1·E2·E4·E5 는 §8 추천대로. **E3(전환 시각)은 사용자가 정한다** — 정해지기 전에는 전환하지 않는다.
- 상태: **준비안(실행 전).** 인증서 발급·비밀 생성·ES 재시작·배포는 이 문서의 §7 절차를 보고 사용자가 따로 확인한 뒤에만 한다.
- 사용자 결정(2026-11-30): 신뢰 설정은 **ES 접속에만 LAN CA**(Spring SSL 묶음), 인증서 검증을 끄는 방식은 쓰지 않는다. 초기화·관리 권한은 상시 서비스 계정과 분리.
- 범위: pc3 `es-search` 만. 로그 ES(`es-logs`, pc4)는 이번 범위 밖(§8 결정 E5).

## 1. 지금 상태 (2026-11-30 관측·코드 기준)

- ES 8.18.0 단일 노드, `xpack.security.enabled: "false"`, `9200` LAN 공개, heap 768MB. 인증 없이 누구나 읽기·쓰기.
- LAN 사설 CA 있음(`deploy/lan/tls/tls.sh`, 문서 `docs/architecture/lan-https-private-ca.md`) — 루트 CA 인증서는 저장소, 개인키는 `.secrets/tls`. PC 서버 인증서는 pc2·pc4·pc5 만 있고 **pc3 는 없다.**

## 2. 바꿔야 하는 곳 (검색 ES 에 붙는 모든 것)

| 구성요소 | 지금 | 하는 일 | 바꿀 것 |
|---|---|---|---|
| search-service (Java, pc2) | `http://es-search:9200`, 인증 없음 | 상품 검색·자동완성 읽기, **상품 벡터·꼬리표 부분 갱신**, 검색 기록·최근 검색어·낱말 사전 쓰기·지우기, **동의어 집합 갱신(`_synonyms`, 클러스터 권한)**, **시작 때 색인·별칭 생성(`ensure`)** | HTTPS + 계정, SSL 묶음 |
| chunking-service (Java, pc2) | 같음 | `rag-*` bulk 쓰기·상태 갱신·지우기, **시작 때 색인·별칭 생성** | 같음 |
| embedding-service (Java, pc2) | 같음 | `rag-*` 읽기 | 같음 |
| rag-query-service (Java, pc2) | 같음 | `rag-*` 읽기·`_analyze` | 같음 |
| logstash-search (pc3) | `PMART_ES_URL` | 상품·가격·할인·취급 색인 update/upsert (`manage_template=false`·`ilm_enabled=false` — 틀 관리 권한 불필요) | `user`·`password`·`ssl_certificate_authorities` |
| es-init-search (pc3, 1회 작업) | curl | 동의어 집합·상품 색인·별칭 생성 | 관리 계정 + CA |
| es-exporter-search (pc3) | `--es.uri=http://…` | 클러스터·색인 지표 | 조회 계정 + `--es.ca` |
| ES 컨테이너 healthcheck | `curl -s` (응답 코드 안 봄 — 인증 오류도 "정상") | 기동 확인 | HTTPS + CA + 조회 계정 + `-f` |
| `watch.sh` (PC 1) | `curl http://$ip:9200/_cluster/health`·`products/_search` | 감시 | 조회 계정 + CA |
| `elastic/reindex.sh`·`search-index-metrics.py`·`deploy/lan/checks` (PC 1) | http | 재색인·점검 | 관리/조회 계정 + CA |

## 3. HTTPS

- pc3 서버 인증서를 기존 절차로 발급(`lan.sh tls-issue pc3` — 1년, 기존 규칙). SAN = `IP:192.168.0.222` + pc3 컴퓨터 이름 + **`DNS:es-search`**(서비스들이 이 이름으로 부른다 — `tls/extra-sans.conf` 에 `pc3 es-search` 한 줄).
- ES: `xpack.security.http.ssl.enabled: true`, 인증서·키는 `.secrets/tls/pc3.crt·key` 를 읽기 전용으로 마운트. 단일 노드라 노드 사이(transport) TLS 는 필요 없다.
- 클라이언트 신뢰: Java 네 서비스는 **Spring SSL 묶음**(`spring.ssl.bundle.pem.es-search.truststore.certificate`)에 루트 CA 인증서(공개값)만 넣고 ES 용 HTTP 클라이언트에만 건다 — 다른 외부 HTTPS(GitHub·결제사)는 JDK 기본 신뢰 그대로. 나머지는 CA 파일을 마운트(`deploy/lan/tls/pmart-lan-root-ca.crt`).
- 만료: 기존 `watch.sh` 의 인증서 만료 경고(30일 전)가 pc3 도 본다.

## 4. 계정·역할 (안 — 이름·범위 확인 필요)

| 계정 | 역할 | 권한 |
|---|---|---|
| `pmart-search-service` | `pmart_search_service` | 색인 `products*`·`sku-*`: read·view_index_metadata(시작 때 있는지 확인) · `products*`: write(벡터·꼬리표 부분 갱신) · `search-log*`·`search-recent*`·`search-terms*`·`search-synonym-rules*`: read·write·delete · 클러스터 `manage_search_synonyms` |
| `pmart-logstash-search` | `pmart_logstash_search` | `products*`·`sku-prices*`·`sku-discounts*`·`sku-handlings*`: write · 클러스터 `monitor`(출력 플러그인 연결 확인) |
| `pmart-chunking` | `pmart_chunking` | `rag-operator*`·`rag-customer*`: read·write·view_index_metadata |
| `pmart-embedding` | `pmart_rag_read` | `rag-operator*`·`rag-customer*`: read·view_index_metadata |
| `pmart-rag-query` | `pmart_rag_query` | 위 + **`indices:admin/analyze`** — 읽기 권한만으로는 `_analyze` 가 403(2026-11-30 `SecuredElasticsearchIT` 에서 확인) |
| `pmart-es-monitor` | `pmart_es_monitor` | 클러스터 `monitor`, 모든 색인 `monitor` — exporter·healthcheck·watch |
| `pmart-es-init` | `pmart_es_init` | 위 색인 패턴의 `create_index`·`manage`(별칭), 클러스터 `manage_search_synonyms` — **1회 작업·재색인 때만** |
| `pmart-ops-read` | `pmart_ops_read` | 모든 업무 색인 read + `monitor` — PC 1 점검 스크립트 |
| `elastic`(기본 관리자) | superuser | 처음 역할·계정을 만들 때만. 서비스·작업이 쓰지 않는다 |

- **search-service 는 조회 전용이 아니다**(사용자 지시) — 위처럼 벡터 갱신·검색 기록 쓰기·동의어 갱신 권한을 따로 준다.
- 업무 투영 색인(주문 등, 단계 C)은 아직 없다 — 생기면 그 색인의 쓰기 계정(투영 담당)과 읽기 계정(질문 진입점)을 따로 만든다. `pmart-ops-read` 에는 넣지 않는다(개인정보 — 필요하면 따로 결정).

## 5. 비밀값

- 비밀번호는 PC 1 에서 무작위로 만든다(기존 `init-secrets.sh` 와 같은 방식 `openssl rand -hex 24`, 화면에 출력하지 않음) → `.secrets/es-search-<계정>-password`(git 제외).
- Spring 서비스 넷: Vault `config/<서비스>,lan` 에 `pmart.<서비스>.elasticsearch-password`. **Vault 에 넣는 명령은 값이 화면·기록에 남지 않게 만들어 드리고 사용자가 별도 터미널에서 실행한다.**
- Logstash·exporter·init·healthcheck: render 가 `.secrets` 에서 컨테이너 환경 변수로(기존 방식).
- 계정 이름·URL·CA 인증서(공개값)는 pmart-config 에.

## 6. 코드 변경 (worktree, 배포 전 — 2026-11-30 넣음)

- **넣음:** 공통 `libraries/common-web` 의 `ElasticsearchAccess`(`pmart.elasticsearch.username`·`password`·`ssl-bundle` — 비어 있으면 지금처럼 인증 없음·기본 신뢰, 계정만 있고 비밀번호 없음·없는 묶음 이름은 시작 실패, `toString` 에 비밀번호 없음). search·chunking·embedding·rag-query 의 ES 클라이언트가 이것으로 기본 인증 머리글과 묶음의 `SSLContext` 를 건다. common-web 을 쓰는 다른 서비스에는 빈 설정 객체 하나가 생길 뿐 동작 변화 없음.
- **색인 생성(결정 E1, 넣음):** `pmart.search.create-indices`·`pmart.chunking.create-index`(기본 true — 로컬·시험은 지금처럼). LAN 에서 false 로 두면 없을 때 분명한 오류. 확인 요청의 401·403 을 "있음"으로 보던 것(search-service `ensure`)을 오류로 고침. render 가 chunking 의 RAG 색인 정의를 `rag-operator-v2.json`·`rag-customer-v2.json` 으로 init 에 넘긴다(**색인 판을 올릴 때 render 의 v2 도 같이** 고친다). LAN 설정 false 는 전환 때 pmart-config 에.
- **할인 보강 실패 지표(결정 E4, 넣음):** `pmart.search.discount.fallback`(카운터). 경보 규칙은 모니터링 설정에서 따로(아직 없음).
- 시험:
  - 이미 넣음(2026-11-30): ES 401·403·연결 실패 때 문서 대조가 벡터를 내리지 않고 일을 넣지 않음, 문서 맞추기 멈춤(`EsAccessFailureTest`), rag-query 가 "답 없음"으로 바꾸지 않음(`RagSearchTest`), 상품 뒤 작업이 아무것도 쓰지 않음(`SemanticEnricherAccessFailureTest`).
  - 넣음(2026-11-30 `SecuredElasticsearchIT`, ES 8.18 이 처음 뜰 때 만드는 자체 CA·HTTPS): 읽기 계정 + SSL 묶음으로 ACTIVE 청크 읽기, 비밀번호 틀림 → 401 예외(빈 색인 아님), CA 를 믿지 않으면 연결 실패(검증 켜짐), 읽기 계정 쓰기 403, `_analyze` 는 rag-query 역할만 200 — 4건 통과.
  - 남음: search-service·chunking 계정(쓰기 범위·동의어·벡터 갱신)과 Logstash 출력(`user`·`password`·`ssl_certificate_authorities` — 설정 파일 변경은 전환 단계)·exporter·healthcheck·`watch.sh` 는 전환 준비 때 시험.

## 7. 전환 절차 (실행 전 — 사용자 확인 필요)

준비(운영 영향 없음)
1. pc3 인증서 발급·`extra-sans.conf` 커밋, 비밀번호 생성, Vault 입력(사용자).
2. 새 코드 이미지 배포 — 설정은 그대로(http·인증 없음)라 동작이 같다. 시험 계정으로 LAN 확인.

전환(상품 검색·RAG 질문·상품 색인 갱신이 잠깐 멈춤 — 실제 시간은 측정해 기록)
3. 감시 끄기(`PMART LAN Watch`) → logstash-search 중지(Kafka 에 쌓임, 소비 위치 유지).
4. es-search 를 보안·HTTPS 설정으로 다시 만든다(데이터 볼륨 그대로). `elastic` 로 역할·계정 생성(스크립트).
5. pmart-config lan: ES 주소 `https://es-search:9200`·계정 이름·CA → 네 서비스 재시작, Logstash·exporter·init 다시 렌더·기동.
6. 확인: 인증 없는 요청 401, 잘못된 CA 연결 실패, 서비스별 필요한 일 성공·권한 밖 403, 상품 검색·RAG 질문 정상, Logstash 지연 0, 문서 대조 0건·상품 뒤 작업 처리량(재임베딩 없음 예상의 실제 값 기록), 감시 켜기.

되돌리기
- es-search 를 `xpack.security.enabled: "false"`·http 로 다시 만들고(같은 볼륨), pmart-config 변경을 되돌린 뒤 서비스·Logstash 재시작. 새 코드는 계정이 비어 있으면 지금처럼 동작하므로 이미지는 그대로 둬도 된다. 보안을 켠 동안 생긴 `.security` 시스템 색인은 남아도 동작에 영향 없음.

## 8. 결정할 것 (추천 먼저)

| # | 내용 | 추천 |
|---|---|---|
| E1 | 색인 생성 권한 | **init 작업으로 옮긴다**(서비스는 확인만). 대안: 서비스에 자기 색인 패턴의 `create_index` 만 — 코드 변경은 없지만 상시 계정이 관리 권한을 갖는다 |
| E2 | 계정 이름·권한표(§4) | 위 안대로 |
| E3 | 전환 시각 | 상품 검색이 멈춰도 되는 때(사용자가 정함) |
| E4 | 할인 색인을 못 읽으면 상품 목록을 **정가로** 보여 주는 지금 동작(`ProductSearch` — 권한을 잘못 주면 할인이 조용히 사라진다) | 동작은 두되 경고 지표·알림을 붙인다. 오류로 바꿀지는 상품 업무 판단 |
| E5 | 로그 ES(`es-logs`) | 이번에는 두고 따로 정한다(앱 로그에 개인정보가 섞이지 않는 규칙이 있어 우선순위가 낮음 — 확인은 안 함) |
