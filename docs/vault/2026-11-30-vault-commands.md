# Vault 명령 모음 (2026-11-30 — 사용자가 직접 실행한 것)

- 전부 **PC 1 의 별도 Git Bash 터미널**에서 실행했다(§5 만 PC 6).
- **명령은 모두 전체 경로로 적는다 — 어느 폴더에서 실행해도 된다**(2026-11-30 저녁: `deploy/lan/...` 상대 경로 명령을 다른 폴더에서 붙여 넣어 실패 — 사용자 "니가 명령어 수정해주던가"). 긴 한 줄 대신 스크립트(§6-2).
- 붙여 넣을 때는 **명령 줄만** — 앞 결과·`$` 기호까지 함께 넣으면 `command not found` 같은 줄이 섞인다.
- 왜 사용자가 실행했나: 이 날 세션의 Vault 쓰기는 Claude Code 자동 권한 검사가 막았다(15:40 무렵) — 세션은 읽기(값 비교)만 했다. 오후 ES 보안 전환(14:29~14:38) 때의 Vault 쓰기는 세션이 했다(사용자 "루트 토큰 파일로 진행해" — 일지 참고).
- 토큰: root 토큰 파일 `C:\development\pmart-project\.pmart-vaultault-root-token`(사본, 원본은 `deploy/lan/.secrets/vault-root-token`). 명령이 파일에서 읽어 화면에 안 남는다. 값·토큰은 문서·메시지에 남기지 않는다.
- **한 줄 명령은 한 줄로 붙여 넣는다** — 줄이 나뉘면 적용되지 않는다(§2-2 에서 실제로 한 번 그랬다).
- 앞날 명령(자동 unseal·루트 토큰·LAN 켜기): [2026-11-29-vault-commands.md](2026-11-29-vault-commands.md). 구성 정본: [vault-server.md](vault-server.md)

## 1. 순서 한눈에

| 시각(KST) | 무엇 | 명령 | 결과 |
|---|---|---|---|
| 15:00 | 스냅샷 링크 저장(14:38 스냅샷) | `vault-remote.sh snapshot-url-save` | 링크로 받은 파일 해시 같음 |
| 15:39 | 투영 계정 비밀번호 — 서비스 경로 | `es-security-vault.sh` | 네 서비스 `same` |
| 15:41 | 투영 계정 비밀번호 — 공유 infra 사본 | 한 줄 PATCH | `200`(판 14) |
| 15:58 | 스냅샷 링크 저장(15:54 스냅샷) | `vault-remote.sh snapshot-url-save` | 링크로 받은 파일 해시 같음 |
| 17:0x | search-service DB 비밀번호 | 한 줄 PATCH | `200`(판 6) |
| (PC 6) | native-secrets 링크·암호 저장 | `native-secrets.sh save` | 받은 파일이 묶음이 아님 — 확인 중 |
| 17:53 | rag-query 주문·상품 계정 비밀번호 — 서비스 경로 | `es-security-vault.sh` | rag-query 판 3(두 필드) |
| 19:08 | 같은 두 비밀번호 — 공유 infra 사본 | 한 줄 PATCH(두 번째, 전체 경로) | `200`(판 15) — 첫 번째는 상대 경로라 실패 |
| 19:09 | 최종 스냅샷 | (세션이 만듦) `pmart-vault-20261130-190910.snap` | 드라이브 올림 대기 |

## 2. 검색 ES 주문 투영 계정 비밀번호 넣기 (15:39~15:41 — 성공)

**왜**: search-service 의 주문 검색 투영(ADR-0103 C1)은 상품 검색과 **다른 ES 계정**(`pmart-search-projection`, 주문 색인 `order-search*` 읽기·쓰기만)을 쓴다. 그 계정 비밀번호를 config-server 가 읽는 Vault 경로에 넣어야 서비스가 ES 에 로그인할 수 있다. 세션의 Vault 쓰기는 자동 권한 검사가 막아서(2026-11-30) 사용자가 직접 실행했다.

**앞 단계**: 비밀번호 파일 `deploy/lan/.secrets/es-search-search-projection-password` — `bash deploy/lan/init-secrets.sh`(없는 파일만 만든다, 기존 비밀번호는 그대로)로 세션이 만들었다.

**토큰**: root 토큰 파일 `C:\development\pmart-project\.pmart-vaultault-root-token`(사본 — 원본은 §4 의 `deploy/lan/.secrets/vault-root-token`). 붙여 넣는 대신 파일에서 읽게 하면 화면에 안 남는다.

### 2-1. 서비스 경로 `config/<앱>,lan` (config-server 가 읽음)
```bash
VAULT_TOKEN="$(tr -d '
' < /c/development/pmart-project/.pmart-vault/vault-root-token)" bash /c/development/pmart-project/pmart-backend/deploy/lan/elastic/es-security-vault.sh
#   또는 그냥 bash /c/development/pmart-project/pmart-backend/deploy/lan/elastic/es-security-vault.sh → 토큰 숨김 입력
```
- 하는 일: 네 서비스(search·chunking·embedding·rag-query)의 `pmart.elasticsearch.password` 를 다시 넣고(같은 값 — 바뀌지 않음), **search-service 에는 `pmart.search.projection.elasticsearch.password` 를 더한다**(PATCH — 다른 필드는 그대로). 끝에 Vault 값이 파일과 같은지 비교한다(값은 안 나온다).
- 받는 결과(2026-11-30 실제):
```
config/search-service,lan — 필드 추가, 확인: same
config/chunking-service,lan — 필드 추가, 확인: same
config/embedding-service,lan — 필드 추가, 확인: same
config/rag-query-service,lan — 필드 추가, 확인: same
끝 — 네 서비스 pmart.elasticsearch.password + search-service 투영 계정
```
- "필드 추가" 는 PATCH 했다는 뜻 — 기존 값이 바뀐 것은 아니다. `diff` 가 나오면 멈춘다(그 경로를 다시 확인).
- 세션 확인: `config/search-service,lan` 판 5, 두 필드 모두 파일과 같음.

### 2-2. 공유 사본 `pmart/shared/lan/infra` (백업·seed 지도와 같게 — 서비스는 안 읽음)
```bash
H=$(mktemp); printf 'header = "X-Vault-Token: %s"
' "$(tr -d '
' < /c/development/pmart-project/.pmart-vault/vault-root-token)" > $H; python -I -c 'import json,sys; print(json.dumps({"data":{"es-search-search-projection-password":open(sys.argv[1]).read().strip()}}))' /c/development/pmart-project/pmart-backend/deploy/lan/.secrets/es-search-search-projection-password | curl -s -K $H --cacert /c/development/pmart-project/pmart-backend/deploy/lan/tls/pmart-lan-root-ca.crt --ssl-revoke-best-effort -o /dev/null -w "%{http_code}
" -X PATCH -H 'Content-Type: application/merge-patch+json' --data-binary @- https://192.168.0.34:8200/v1/pmart/data/shared/lan/infra; rm -f $H
```
- 하는 일: 그 한 필드만 PATCH(merge-patch — 나머지 21개 필드 그대로). 토큰은 임시 파일(끝나면 지움), 비밀번호는 표준입력으로만.
- 받는 결과: 숫자 하나 — `200` 이면 성공. `403` 토큰 권한, `000` Vault 에 닿지 않음(sealed·네트워크).
- 처음에 여러 줄로 나눠 붙였을 때는 적용되지 않았다(판 13 그대로) — **한 줄로** 붙여 넣는다.
- 세션 확인: 판 13 → **14**, ES 필드 9 → 10, 값이 파일과 같음.
- seed 지도 `deploy/vault/seed-map-lan.conf` 에도 같은 줄이 있다(다시 seed 할 때 같이 들어간다).

### 2-3. 그다음 (세션이 실행)
- `bash deploy/lan/elastic/es-security.sh` → pc3 ES 에 역할 `pmart_search_projection`·계정 `pmart-search-projection` 생성, 초기화 계정에 `order-search*` 권한. `--check` 9계정 모두 200.
- search-service 배포(투영 스위치 꺼짐). 그 뒤 스냅샷 15:54 로 새로(§3).

## 3. Vault 스냅샷 링크 저장 (두 번 — 15:00·15:58, 성공)

**왜**: Vault 값이 바뀌면 드라이브의 복원용 스냅샷도 새로 올려야 한다. 링크가 바뀌면 PC 1 에 새 링크를 저장한다(복원 스크립트가 이 링크로 받는다).

1. 세션이 스냅샷을 만든다 — `PC 1 C:\development\pmart-project\pmart-vault-backups\pmart-vault-YYYYMMDD-HHMMSS.snap`.
   - 14:38 은 `vault-remote.sh snapshot`, 15:54 는 Vault API `sys/storage/raft/snapshot`(스크립트가 토큰을 터미널에서만 받아 세션이 못 돌림 — 같은 Raft 스냅샷, pc2 사본 없음).
2. 사용자: 드라이브에 올린다. **기존 파일에 "버전 관리 → 새 버전 업로드" 하면 링크가 안 바뀌어 3번이 필요 없다.** 새 파일이면 공유 "링크가 있는 모든 사용자 — 뷰어", **파일 링크**(`drive.google.com/file/d/…`).
3. 사용자(새 파일일 때):
```bash
bash /c/development/pmart-project/pmart-backend/deploy/vault/vault-remote.sh snapshot-url-save
```
- 받는 결과: `저장: deploy/lan/.secrets/vault-snapshot-url (…bytes)` — 링크는 화면에 안 보인다.
- 세션 확인: 저장된 링크로 받은 파일의 SHA-256 이 새 스냅샷과 같은지. 15:58 — `8d0860ff7fbdf4f7…`(658,812 B) 같음. `.pmart-vault/vault-snapshot-url` 사본도 새로(이전은 `.bak-20261130-1600`).
- **native-secrets 묶음 링크와 헷갈리지 않는다** — 묶음(.enc)은 앞 8바이트가 `Salted__`, 스냅샷은 gzip(`1f 8b`).

## 4. search-service DB 비밀번호 넣기 (D-1 배포 전 — 성공)

**왜**: search-service 가 처음으로 DB(`search_service` — 주문 검색 백필 실행 기록)를 쓴다. 다른 서비스처럼 공용 DB 비밀번호(`deploy/lan/.secrets/db-password`)를 config-server 가 읽는 `config/search-service,lan` 의 `spring.datasource.password` 에 넣는다(다른 필드는 그대로 — PATCH). DB 자체는 배포(`lan.sh deploy pc2`)의 init-db 가 없을 때만 만든다.

```bash
cd /c/development/pmart-project/pmart-backend
H=$(mktemp); printf 'header = "X-Vault-Token: %s"
' "$(tr -d '
' < /c/development/pmart-project/.pmart-vault/vault-root-token)" > $H; python -I -c 'import json,sys; print(json.dumps({"data":{"spring.datasource.password":open(sys.argv[1]).read().strip()}}))' /c/development/pmart-project/pmart-backend/deploy/lan/.secrets/db-password | curl -s -K $H --cacert /c/development/pmart-project/pmart-backend/deploy/lan/tls/pmart-lan-root-ca.crt --ssl-revoke-best-effort -o /dev/null -w "%{http_code}
" -X PATCH -H 'Content-Type: application/merge-patch+json' --data-binary @- "https://192.168.0.34:8200/v1/config/data/search-service,lan"; rm -f $H
```
- 받는 결과: 숫자 하나 — `200` 이면 성공(한 줄로 붙여 넣는다). 세션이 값 비교로 확인한다(값은 안 나온다).
- 그다음: Vault 가 바뀌었으니 스냅샷을 새로 만들고 드라이브 링크를 바꾼다(§3 과 같은 방법).
- 세션 확인(17:05 KST 무렵): `config/search-service,lan` 판 5 → **6**, `spring.datasource.password` 가 `db-password` 파일과 같음(order·payment·claim-service 와도 같은 값 — 새 비밀번호가 아니라 복사).
- 그 뒤 배포에서 `search_service` DB 가 생기고(init-db) Flyway V1 `search_backfill_run` 적용, 백필 99건 — DB 와 99/99 일치.

## 5. (PC 6) native-secrets 링크·암호 저장 — 확인 중

**왜**: PC 6(집 포함 네이티브 환경)이 드라이브의 비밀 묶음(.enc)을 묻지 않고 받게, 링크와 묶음 암호를 그 PC 의 `<pmart-project>/.pmart-vault/` 에 한 번 저장한다. 원본은 로컬 키 폴더(`D:/pmart-keys`)이고 드라이브는 채울 때만(Eum 방식 — 사용자 결정).

PC 6 (백엔드 clone 이 빌드 고정 커밋이라 당분간 사본 스크립트):
```bash
PMART_NATIVE_URL_FILE=D:/development/pmart-project/.pmart-vault/native-secrets-url PMART_NATIVE_PASS_FILE=D:/development/pmart-project/.pmart-vault/native-secrets-pass bash D:/pmart-keys/native-secrets.sh save
```
다른 PC(집 등) — 저장소 main 의 스크립트, 환경 변수 없이:
```bash
bash /c/development/pmart-project/pmart-backend/deploy/vault/native-secrets.sh save
```
- 받은 결과(PC 6 보고): "받은 것이 묶음 파일이 아니다" + `line 83: ignored null byte` — 받은 파일이 .enc 가 아닌 바이너리. 링크가 스냅샷(.snap)을 가리키는 것으로 추정(확인 전).
- 확인법(값 없이 형식만): 받은 파일 앞 4바이트 `head -c 4 파일 | od -An -tx1` → `53 61 6c 74` 묶음 / `1f 8b` 스냅샷(gzip) / `50 4b` zip. 드라이브의 `.enc` 파일 자체의 링크로 다시 `save`.

## 6. rag-query 주문·상품 전용 ES 계정 비밀번호 (17:53·19:08 — 성공)

**왜**: rag-query 의 주문 읽기를 전용 계정 `pmart-rag-orders`(order-search* 읽기만)로 떼고, 상품 검색 전용 `pmart-rag-product`(상품 ES First 단계 3 부터)를 함께 만든다 — 사용자 "주문읽기도 떼어내줘"(Vault 입력·스냅샷을 한 번에). 비밀번호 파일 `deploy/lan/.secrets/es-search-rag-orders-password`·`es-search-rag-product-password` 는 세션이 만들었다(값 출력 없음).

### 6-1. 서비스 경로 `config/rag-query-service,lan`
```bash
VAULT_TOKEN="$(tr -d '

' < /c/development/pmart-project/.pmart-vault/vault-root-token)" bash /c/development/pmart-project/pmart-backend/deploy/lan/elastic/es-security-vault.sh
```
- 네 서비스 + search-service 투영 + rag-query 주문(`pmart.rag-query.orders.elasticsearch.password`)·상품(`pmart.rag-query.products.elasticsearch.password`). 끝에 경로마다 `확인: same`.
- **주의(실제 사고)**: 이 입력이 새 rag-query 배포보다 먼저 끝나 있었는데 설정에 계정 이름이 없어, 새 rag-query 가 "비밀번호만 있는 계정"을 거부하고 약 5분 기동 못 함(18:56~19:00 KST) → 설정 저장소 `6b716db`(username `pmart-rag-orders`) 로 복구. 계정 이름 설정을 먼저 넣고 배포한다.

### 6-2. 공유 infra 사본 — 스크립트(2026-11-30 저녁 새로)
```bash
bash /c/development/pmart-project/pmart-backend/deploy/lan/elastic/es-search-infra-copy.sh --check   # 비교만
bash /c/development/pmart-project/pmart-backend/deploy/lan/elastic/es-search-infra-copy.sh           # 맞추기
```
- `deploy/lan/.secrets/es-search-*-password` 전부를 `pmart/shared/lan/infra` 에 **파일 그대로(끝 줄바꿈 포함 — seed 지도 raw)** 맞춘다. 토큰은 `.pmart-vault/vault-root-token` 에서 읽는다(없으면 숨김 입력). 값은 화면에 안 나온다.
- 받는 결과: 필드마다 `same`/`diff`/`missing` → (맞추기) `PATCH 200` → `확인: 모두 같음`.
- 2026-11-30 확인(--check): 기존 9개 same, **한 줄 명령으로 넣은 투영·주문·상품 3개는 끝 줄바꿈이 빠져 diff**(값은 같음) — 맞추기를 한 번 돌리면 형식이 같아진다. 그 뒤 스냅샷을 다시.

### 6-3. 그다음 (세션이 실행)
- pc3 `es-security.sh` — 역할 `pmart_rag_orders`·`pmart_rag_product`, 계정 두 개(--check 11/11), 확인 뒤 `pmart_rag_query` 에서 order-search 읽기 뺌(`f0dece058`). `_has_privileges`: rag-query = 문서만, rag-orders = 주문만, rag-product = 상품만.
- 확인: 상담원 주문 질문 ORDER·READY, 문서 질문 HYBRID — 주문 답은 새 계정으로만 나온다.
- 스냅샷 `pmart-vault-20261130-190910.snap`(669,899 B, index 3105, SHA-256 `2b49065f257aabc2`) — 6-2 맞추기를 돌리면 다시 만든다.


## 7. rag-query 검색자 키 + 공유 사본 형식 맞추기 (23:00 KST — 세션이 실행)

**왜**: 상품 검색을 rag-query 로 옮기면(ADR-0104) 검색 기록·최근 검색어를 rag-query 가 남긴다 — search-service 와 **같은** 검색자 HMAC 키가 필요(새 키 아님). 앞서 미룬 공유 infra 사본 형식 맞추기를 스냅샷 전에 함께(사용자 "다음 스냅샷할때 말해줘").

1. 형식 맞추기(세션 실행 — 허용됨): `bash /c/development/pmart-project/pmart-backend/deploy/lan/elastic/es-search-infra-copy.sh` → 투영·주문·상품 3개 diff → `PATCH 200` → `--check` "모두 같음".
2. 키 넣기: 세션의 일반 curl PATCH 는 자동 권한 검사가 막음 → 사용자 "b로 해" — **전용 스크립트 하나만 허용하는 규칙**을 `.claude/settings.local.json` 에 추가(`Bash(bash /c/development/pmart-project/pmart-backend/deploy/vault/vault-patch-field.sh *)`).
```bash
bash /c/development/pmart-project/pmart-backend/deploy/vault/vault-patch-field.sh "config/rag-query-service,lan" pmart.search.searcher-hash-key /c/development/pmart-project/pmart-backend/deploy/lan/.secrets/search-searcher-hash-key
```
- `vault-patch-field.sh <경로> <필드> <값 파일>`: 경로는 `config/<앱>,lan`·`pmart/shared/lan/...` 만, 값 파일은 `deploy/lan/.secrets/` 아래만, 값은 화면에 안 나옴, 넣은 뒤 파일과 비교(`확인: same`).
- 결과: `PATCH … → 200`, `확인: same`. 세션 확인: `config/rag-query-service,lan` 판 3 → **4**(필드 4), search-service 의 키와 같음.
3. 스냅샷(세션, Vault API): `pmart-vault-backups\pmart-vault-20261130-230849.snap`(680,722 B, gzip, SHA-256 `6b77cf5300694976`). **드라이브 업로드는 사용자가 2026-12-01 09:00** — 올린 뒤 세션이 링크로 받은 파일 SHA 비교(§3 방법, 새 파일이면 `vault-remote.sh snapshot-url-save`).
- rag-query 는 다음 재시작 때 키를 읽는다(지금은 그림자 — 게이트웨이 전환 때 재시작).
