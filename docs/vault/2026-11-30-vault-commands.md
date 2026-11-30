# Vault 명령 모음 (2026-11-30 — 사용자가 직접 실행한 것)

- 전부 **PC 1 의 별도 Git Bash 터미널**에서 실행했다(§5 만 PC 6). 시작 위치:
```bash
cd /c/development/pmart-project/pmart-backend
```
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

## 2. 검색 ES 주문 투영 계정 비밀번호 넣기 (15:39~15:41 — 성공)

**왜**: search-service 의 주문 검색 투영(ADR-0103 C1)은 상품 검색과 **다른 ES 계정**(`pmart-search-projection`, 주문 색인 `order-search*` 읽기·쓰기만)을 쓴다. 그 계정 비밀번호를 config-server 가 읽는 Vault 경로에 넣어야 서비스가 ES 에 로그인할 수 있다. 세션의 Vault 쓰기는 자동 권한 검사가 막아서(2026-11-30) 사용자가 직접 실행했다.

**앞 단계**: 비밀번호 파일 `deploy/lan/.secrets/es-search-search-projection-password` — `bash deploy/lan/init-secrets.sh`(없는 파일만 만든다, 기존 비밀번호는 그대로)로 세션이 만들었다.

**토큰**: root 토큰 파일 `C:\development\pmart-project\.pmart-vaultault-root-token`(사본 — 원본은 §4 의 `deploy/lan/.secrets/vault-root-token`). 붙여 넣는 대신 파일에서 읽게 하면 화면에 안 남는다.

### 2-1. 서비스 경로 `config/<앱>,lan` (config-server 가 읽음)
```bash
VAULT_TOKEN="$(tr -d '
' < /c/development/pmart-project/.pmart-vault/vault-root-token)" bash deploy/lan/elastic/es-security-vault.sh
#   또는 그냥 bash deploy/lan/elastic/es-security-vault.sh → 토큰 숨김 입력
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
' < /c/development/pmart-project/.pmart-vault/vault-root-token)" > $H; python -I -c 'import json,sys; print(json.dumps({"data":{"es-search-search-projection-password":open(sys.argv[1]).read().strip()}}))' deploy/lan/.secrets/es-search-search-projection-password | curl -s -K $H --cacert deploy/lan/tls/pmart-lan-root-ca.crt --ssl-revoke-best-effort -o /dev/null -w "%{http_code}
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
bash deploy/vault/vault-remote.sh snapshot-url-save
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
' < /c/development/pmart-project/.pmart-vault/vault-root-token)" > $H; python -I -c 'import json,sys; print(json.dumps({"data":{"spring.datasource.password":open(sys.argv[1]).read().strip()}}))' deploy/lan/.secrets/db-password | curl -s -K $H --cacert deploy/lan/tls/pmart-lan-root-ca.crt --ssl-revoke-best-effort -o /dev/null -w "%{http_code}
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
bash deploy/vault/native-secrets.sh save
```
- 받은 결과(PC 6 보고): "받은 것이 묶음 파일이 아니다" + `line 83: ignored null byte` — 받은 파일이 .enc 가 아닌 바이너리. 링크가 스냅샷(.snap)을 가리키는 것으로 추정(확인 전).
- 확인법(값 없이 형식만): 받은 파일 앞 4바이트 `head -c 4 파일 | od -An -tx1` → `53 61 6c 74` 묶음 / `1f 8b` 스냅샷(gzip) / `50 4b` zip. 드라이브의 `.enc` 파일 자체의 링크로 다시 `save`.
