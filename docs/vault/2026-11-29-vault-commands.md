# Vault 명령 모음 (2026-11-29 오후 — 자동 unseal 확인과 루트 토큰)

- 전부 **PC 1 의 별도 Git Bash 터미널**에서 실행한다. pc2 에 직접 갈 필요 없다(ssh 로 처리).
- 토큰·키·링크는 물을 때 붙여 넣는다(화면에 안 보임). 대화의 `!` 로 실행하지 않고, 값은 문서·메시지에 남기지 않는다.
- 구성·운영 정본: [vault-server.md](vault-server.md)

먼저 저장소 폴더로:
```bash
cd /c/development/pmart-project/pmart-backend
```

## 1. 상태 보기 (입력 없음)
```bash
bash deploy/vault/vault-remote.sh status                       # sealed / unsealed, 컨테이너, 운영 폴더
bash deploy/vault/vault-remote.sh logs | grep -a auto-unseal   # 자동 unseal 결과 줄
bash deploy/vault/vault-remote.sh audit 8                      # 감사 로그 마지막 8건(값 없음)
```

## 2. 자동 unseal — 구글 드라이브 링크 (2026-11-29 14:18 성공)
```bash
bash deploy/vault/vault-remote.sh unseal-url-save   # 키 파일의 공유 링크 한 줄 입력
bash deploy/vault/vault-remote.sh restart           # 다시 시작 → 스스로 풀려야 한다
bash deploy/vault/vault-remote.sh status            # 30초쯤 뒤 unsealed 확인
```
- 링크는 **파일 링크**(`drive.google.com/file/d/…`)여야 한다. **폴더 링크는 안 된다**(이번 실패 원인).
- 공유는 "링크가 있는 모든 사용자 — 뷰어".
- 성공 로그: `[auto-unseal] unsealed (구글 드라이브 링크)`

### 저장된 링크의 종류 확인 (링크 값은 안 나온다)
```bash
ssh pmart-pc2 "switch -Regex (Get-Content C:/development/pmart-project/.pmart-vault/unseal-keys-url -TotalCount 1) { '/folders/' {'FOLDER'; break} '/file/d/|[?&]id=' {'FILE'; break} default {'OTHER'} }"
```
- `FILE` 정상 / `FOLDER` 파일 링크로 바꿔야 함 / `OTHER` 드라이브 링크 아님
- ssh 의 `post-quantum` 경고는 안내문이다.

| 로그 | 뜻 |
|---|---|
| `키를 못 받음` | 링크에서 키를 하나도 못 가져옴(폴더 링크·로그인 필요·접속 실패·파일에 키 없음) |
| `키 N 개로 풀리지 않음` | 키는 받았는데 틀림 |

## 3. 손으로 unseal (자동이 안 될 때)
```bash
bash deploy/vault/vault-remote.sh unseal   # unseal 키 2개
```

## 4. 루트 토큰 만들기 (2026-11-29 14시대 발급 완료)

- 이번에는 사용자 지시로 세션이 pc2 에 저장된 드라이브 링크에서 키를 받아(메모리에서만, 화면에 안 냄) 실행했다. 아래는 손으로 다시 만들 때의 방법.
```bash
bash deploy/vault/vault-remote.sh generate-root   # unseal 키 2개
```
- Vault 가 unsealed 여야 한다.
- 결과는 화면에 안 나오고 PC 1 `deploy/lan/.secrets/vault-root-token`(Git 제외)에만 저장된다. 이전 파일은 `.bak-*`.
- 성공 출력: `루트 토큰 저장: … — 정책 ['root'], 만료 없음`
- unseal 키는 바뀌지 않고, 기존 관리자·배포 토큰도 그대로 동작한다.
- **루트 토큰을 자동 unseal 이 읽는 파일(링크 공유)에 넣지 않는다** — 별도의 비공개 파일로 둔다.
- 2026-11-29 PC 1 임시 Vault 1.21.4 시험: sealed·같은 키 두 번·틀린 키는 중단(시도 취소, 남는 파일 없음), 정상·재생성 통과. 실제 Vault 발급도 성공(`root` 정책, 만료 없음).

## 5. LAN 켜기 (Vault 가 unsealed 인 뒤 — 2026-11-29 14:5x 실행, zipkin 순서를 고친 뒤 통과)
```bash
bash deploy/lan/lan-power.sh start --dry-run   # 켤 것만 보기
bash deploy/lan/lan-power.sh start             # 의존 순서로 켜고 감시 작업도 다시 켬
```

## 6. 검색 ES 주문 투영 계정 비밀번호 넣기 (2026-11-30 16시대 — 사용자가 직접 실행, 성공)

**왜**: search-service 의 주문 검색 투영(ADR-0103 C1)은 상품 검색과 **다른 ES 계정**(`pmart-search-projection`, 주문 색인 `order-search*` 읽기·쓰기만)을 쓴다. 그 계정 비밀번호를 config-server 가 읽는 Vault 경로에 넣어야 서비스가 ES 에 로그인할 수 있다. 세션의 Vault 쓰기는 자동 권한 검사가 막아서(2026-11-30) 사용자가 직접 실행했다.

**앞 단계**: 비밀번호 파일 `deploy/lan/.secrets/es-search-search-projection-password` — `bash deploy/lan/init-secrets.sh`(없는 파일만 만든다, 기존 비밀번호는 그대로)로 세션이 만들었다.

**토큰**: root 토큰 파일 `C:\development\pmart-project\.pmart-vaultault-root-token`(사본 — 원본은 §4 의 `deploy/lan/.secrets/vault-root-token`). 붙여 넣는 대신 파일에서 읽게 하면 화면에 안 남는다.

### 6-1. 서비스 경로 `config/<앱>,lan` (config-server 가 읽음)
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

### 6-2. 공유 사본 `pmart/shared/lan/infra` (백업·seed 지도와 같게 — 서비스는 안 읽음)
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

### 6-3. 그다음 (세션이 실행)
- `bash deploy/lan/elastic/es-security.sh` → pc3 ES 에 역할 `pmart_search_projection`·계정 `pmart-search-projection` 생성, 초기화 계정에 `order-search*` 권한. `--check` 9계정 모두 200.
- search-service 배포(투영 스위치 꺼짐). 스냅샷 갱신은 아직 — Vault 가 바뀌었으니 필요하면 `vault-remote.sh` 스냅샷 후 **새 링크를 저장**한다(2026-11-30 지적).

## 7. search-service DB 비밀번호 넣기 (2026-11-30 — D-1 배포 전, 사용자가 직접 실행)

**왜**: search-service 가 처음으로 DB(`search_service` — 주문 검색 백필 실행 기록)를 쓴다. 다른 서비스처럼 공용 DB 비밀번호(`deploy/lan/.secrets/db-password`)를 config-server 가 읽는 `config/search-service,lan` 의 `spring.datasource.password` 에 넣는다(다른 필드는 그대로 — PATCH). DB 자체는 배포(`lan.sh deploy pc2`)의 init-db 가 없을 때만 만든다.

```bash
cd /c/development/pmart-project/pmart-backend
H=$(mktemp); printf 'header = "X-Vault-Token: %s"
' "$(tr -d '
' < /c/development/pmart-project/.pmart-vault/vault-root-token)" > $H; python -I -c 'import json,sys; print(json.dumps({"data":{"spring.datasource.password":open(sys.argv[1]).read().strip()}}))' deploy/lan/.secrets/db-password | curl -s -K $H --cacert deploy/lan/tls/pmart-lan-root-ca.crt --ssl-revoke-best-effort -o /dev/null -w "%{http_code}
" -X PATCH -H 'Content-Type: application/merge-patch+json' --data-binary @- "https://192.168.0.34:8200/v1/config/data/search-service,lan"; rm -f $H
```
- 받는 결과: 숫자 하나 — `200` 이면 성공(한 줄로 붙여 넣는다). 세션이 값 비교로 확인한다(값은 안 나온다).
- 그다음: Vault 가 바뀌었으니 스냅샷을 새로 만들고 드라이브 링크를 바꾼다(§6 과 같은 방법).
