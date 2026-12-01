# LAN 초기 구동 순서 (PC 재부팅·전체 정지 뒤 다시 켤 때)

- 작성: 2026-12-01 PC 1 (사용자 "구동순서도 md 파일에 넣어줘 — 초기 구동순서야")
- 정본: 단계·구성요소 목록은 `deploy/lan/lan-power.sh` 첫머리 주석과 `tier_of` 가 정본이다. 이 문서는 그 순서를 사람이 따라 하기 쉽게 풀어 쓴 것 — 구성요소가 바뀌면 스크립트를 먼저 고친다.
- 끄기는 **stop**(정지)만 — `down`(삭제)은 쓰지 않는다. 볼륨 정리(prune) 금지.
- 관련 사고: `docs/operations/2026-11-29-lan-start-zipkin-order-incident.md`(순서가 틀려 zipkin 이 멈춤), `docs/operations/2026-11-29-lan-stop-watch-restart-incident.md`(감시가 멈춘 컨테이너를 되살림)

## 0. 켜기 전
1. PC 1~5 를 켜고 Docker Desktop 이 떠 있는지 본다.
2. PC 1 메모리 확인(4GB 아래면 무거운 작업을 미룬다): `powershell -NoProfile -Command "[int]((Get-CimInstance Win32_OperatingSystem).FreePhysicalMemory/1024)"`

## 1. Vault (pc2, 별도 compose 프로젝트 pmart-vault — lan-power.sh 가 건드리지 않는다)
config-server 가 비밀을 Vault 에서 받으므로 **가장 먼저** unsealed 여야 한다.
```bash
bash deploy/vault/vault-remote.sh status     # sealed / unsealed 확인
bash deploy/vault/vault-remote.sh start      # 멈춰 있으면 컨테이너만 켬(켜면 sealed — 자동 unseal 키가 있으면 스스로 풂)
bash deploy/vault/vault-remote.sh unseal     # 자동으로 안 풀렸을 때만 — unseal 키 2개를 숨김 입력
```
- 자동 unseal: 구글 드라이브 링크(`unseal-url-save`) 또는 pc2 키 파일(`unseal-keys-save`)이 있으면 켤 때 스스로 푼다.
- 복원이 필요하면 최신 스냅샷(지금 `pmart-vault-20261201-093729.snap`, 링크는 `deploy/lan/.secrets/vault-snapshot-url`)을 쓴다.

## 2. PMart 컨테이너 (pmart-lan) — 의존 순서 정순
```bash
bash deploy/lan/lan-power.sh start --dry-run   # 무엇을 어떤 순서로 켤지 먼저 보기
bash deploy/lan/lan-power.sh start             # 단계마다 전 PC 를 함께 켜고 running·healthy 까지 기다린 뒤 다음 단계
```
| 순서 | 단계 | 구성요소 | 왜 이 순서 |
|---|---|---|---|
| 1 | 9 관측 | log-shipper, host-disk, prometheus, alertmanager, grafana | 뒤 단계의 기동 문제를 보려고 가장 먼저 |
| 2 | 8 저장소 | redis, postgres(PC 마다), rag-pgvector | 모든 서비스의 DB |
| 3 | 7 Kafka | kafka-1·2·3 | 사건 발행·소비 |
| 4 | 6 중간 인프라 | keycloak, roundcube, mailserver, ollama, kibana, logstash-*, es-*(검색·로그), s3 | 로그인·검색 색인·RAG 모델·파일 |
| 5 | 5 config-server | config-server | **Vault 가 unsealed** 여야 비밀을 준다 — `/actuator/health` 200 까지 기다림 |
| 6 | 4 eureka | eureka-server | 서비스 등록 — 게이트웨이가 lb:// 로 찾는다 |
| 7 | 3 인증 | auth-service, employee-auth-service, rider-auth-service | 다른 서비스가 토큰 검증에 쓴다 |
| 8 | 2 업무 서비스 | 나머지 *-service(hybrid-query-service 포함), backoffice-bff | 설정·등록·인증이 다 선 뒤 |
| 9 | 1 입구·보조 | api-gateway, *-web, api-docs, relay, connect(Debezium)·registrar, mail-provisioner, exporter, log-janitor, zipkin | 게이트웨이는 서비스가 다 선 뒤 열고, zipkin 은 저장소(es-logs)가 선 뒤라야 healthy |

- 감시(PC 1 예약 작업 'PMart LAN Watch' — 5분마다 멈춘 구성요소를 되살림)는 스크립트가 **다 켠 뒤** 다시 켠다.
- 한 번만 도는 컨테이너(es-init-*, mail-accounts-init, RAG ingest)는 켜지 않는다 — 새로 설치할 때만 따로 돌린다.
- 꺼져 있게 정한 앱(`deploy/lan/disabled-apps.conf` — 옛 RAG ai-assistant·customer-assistant)은 켜지 않는다.
- 끌 때는 반대(`lan-power.sh stop`): 감시를 먼저 끄고 1 → 9 단계(관측이 마지막).

## 3. 켠 뒤 확인
```bash
bash deploy/lan/lan.sh status all                                   # 모든 컨테이너 running·healthy
curl -s -o /dev/null -w "%{http_code}\n" http://192.168.0.40:8080/api/v1/search/suggestions   # 게이트웨이 → hybrid-query 200
curl -s -o /dev/null -w "%{http_code}\n" http://192.168.0.40:8517/actuator/health/readiness   # hybrid-query 200
bash deploy/lan/lan.sh rag-warm pc2                                  # ollama 대화 모델 미리 올리기(재시작 뒤 한 번 — 첫 적재 약 30초)
bash deploy/lan/lan.sh web-sync                                      # 웹 5개 판이 main 과 같은지
bash deploy/lan/elastic/es-security.sh --check                       # 검색 ES 계정 인증 200
```
- 게이트웨이를 거친 질문 한 번(업무 도우미·상품 검색)으로 끝까지 도는지 본다.
- Kafka 소비 지연·DLT 는 Grafana 대시보드로 본다.

## 4. 새로 설치할 때만 (참고 — 재부팅에는 필요 없음)
비밀 만들기(`deploy/lan/init-secrets.sh`) → `lan.sh render` → Vault 시드(`deploy/vault/seed.sh`) → 검색 ES 계정·역할(`deploy/lan/elastic/es-security.sh`, `es-security-vault.sh`) → `lan.sh deploy all` → 한 번만 도는 작업(es-init-*, mail-accounts-init) → 색인 재생(`deploy/lan/elastic/REINDEX.md`) → 위 3 확인. 자세한 것은 각 스크립트 첫머리 주석이 정본이다.
