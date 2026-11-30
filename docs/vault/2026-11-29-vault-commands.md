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

## 6. 다음 날(2026-11-30) 명령

- [2026-11-30-vault-commands.md](2026-11-30-vault-commands.md) — 투영 계정 비밀번호·스냅샷 링크·search-service DB 비밀번호(사용자가 직접 실행한 것).
