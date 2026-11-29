# LAN Vault 백업과 로컬 관리 최소화 구성 (2026-11-29)

- 상태: **구성 결정**(사용자 "추천구성으로 할건데"). 백업 명령·자동화·복원 시험·로컬 정리는 **아직 하지 않았다**(아래 "할 일").
- 관련: [vault-server.md](vault-server.md)(운영 정본), ADR-0100·0101·0102

## 목표
로컬에서 관리할 것을 줄인다. 평문 원본 파일을 따로 두지 않고, **정본은 Vault, 백업은 구글 드라이브**.
드라이브에서 무언가를 받으려면 그것을 받을 열쇠(링크·토큰)는 로컬에 있어야 하므로 0 으로는 만들 수 없다.

## 무엇을 어디에
| 위치 | 두는 것 | 비고 |
|---|---|---|
| pc2 Vault 볼륨 `pmart-vault_data` | **비밀의 정본** | 평소에는 여기서 고친다. Vault 가 암호화 |
| 드라이브 — 링크 공유 파일 | unseal 키 | 지금 그대로. Vault 가 켜질 때 받아 자동 unseal |
| 드라이브 — **비공개** 폴더(위와 다른 곳) | 스냅샷 백업 | 링크 공유하지 않는다 |
| pc2 로컬 | `.pmart-vault\unseal-keys-url`, TLS 인증서·개인키 | |
| PC 1 로컬 | `deploy/lan/.secrets/vault-root-token`, 배포에 쓰는 `.secrets` 원본 | ADR-0102 |

**규칙: 스냅샷과 unseal 키를 같은 폴더·같은 공유 설정에 두지 않는다.** 둘을 함께 얻으면 Vault 전체가 열린다.

## 스냅샷을 드라이브에 올리는 방법
| 방법 | 자동화 | 로컬에 더 필요한 것 |
|---|---|---|
| **웹에서 손으로** — 스냅샷 파일을 drive.google.com 에 올림 | 안 됨 | 없음 |
| Google Drive 데스크톱 앱 — 동기화 폴더에 저장 | 됨(예약 작업) | 앱 설치·로그인 |
| Drive API 로 업로드 | 됨 | OAuth 또는 서비스 계정 키 파일 |

웹으로도 된다. 다만 **웹은 사람이 올리는 방식**이다. 자동으로 올리려면 데스크톱 앱이나 API 가 필요하다.

**정한 것(2026-11-29 사용자)**: 비밀을 자주 바꾸지 않으므로 **자동 백업은 하지 않는다 — 손으로 올리고 받는다.** 손으로 하는 방법은 **웹을 추천**(설치·로그인 정보가 PC 에 남지 않음).

### 데스크톱 앱을 쓸 경우 — 되는 것
설치하고 로그인하면 드라이브가 PC 의 폴더(보통 `G:\`)처럼 보여, 스크립트가 따로 키 없이 읽고 쓸 수 있다(비공개 파일도). 폴더에 저장하면 올라가고, 읽으면 내려받는다.

### 데스크톱 앱의 조건과 한계 (이 PC 에서 시험하지 않음)
- 앱이 **실행 중이고 로그인돼 있어야** 한다. Windows 에 아무도 로그인하지 않은 상태에서는 동작하지 않는다.
- 그 PC 의 Windows 계정을 쓸 수 있으면 **드라이브의 비공개 파일도 모두 읽을 수 있다** — 키 파일을 안 두는 대신 로그인 정보가 PC 에 남는다.
- 전용 구글 계정이 아니면 개인 드라이브 전체가 그 PC 에 보인다.
- Docker 컨테이너에 가상 드라이브를 직접 연결하는 것은 잘 안 될 수 있다 → **Vault 자동 unseal 은 지금의 링크 방식을 유지**한다.

### 웹에서 손으로 (지금 바로 가능)
1. 스냅샷 만들기 — 둘 중 하나
   - PC 1 터미널: `bash deploy/vault/vault-remote.sh snapshot`(토큰 입력) → PC 1 `C:\development\pmart-project\pmart-vault-backups\`
   - Vault 웹 화면 `https://192.168.0.34:8200` 에 루트 토큰으로 로그인 → Raft Storage 의 스냅샷 내려받기(이 저장소 판에서 화면 동작은 **확인 안 함**)
2. 브라우저로 드라이브의 **비공개 백업 폴더**에 올린다.
3. 올라간 것을 확인한 뒤 PC 1 의 로컬 사본은 지운다.

**언제 올리나**: Vault 의 비밀·정책을 바꾼 뒤.

## 복원 순서 (2026-11-29 실제 LAN Vault 에서 한 번 성공 — 삭제 뒤 드라이브 링크 스냅샷으로)
명령: `python deploy/vault/restore_snapshot.py https://192.168.0.34:8200 deploy/lan/tls/pmart-lan-root-ca.crt @deploy/lan/.secrets/vault-snapshot-url` (링크 저장은 `vault-remote.sh snapshot-url-save`) → `vault-remote.sh restart`(자동 unseal).
1. 새 Vault 를 띄운다.
2. 임시 키로 init → 임시 키로 unseal(복원하면 버려진다).
3. `vault operator raft snapshot restore -force <파일.snap>`
4. **원래 unseal 키 2개**로 unseal.
5. 경로 수·값을 확인하고, config-server 응답에 Vault 출처가 나오는지 본다.

## 알아 둘 것
- 컨테이너를 지워도 데이터는 남는다. **볼륨을 지우면 사라진다**(`compose down -v`, `volume rm`, `volume prune -a`, Docker Desktop 초기화).
- **unseal 키를 잃으면 데이터와 스냅샷이 있어도 열 수 없다.** 키 파일의 사본을 하나 더 둔다.
- 15:13 스냅샷(`pmart-vault-20261129-151337.snap`)은 pc2 와 PC 1 `pmart-vault-backups` 에 있다. 드라이브에는 아직 올리지 않았다.

## 할 일 (순서)
1. [x] **복원 시험** — PC 1 임시 Vault, 이어서 실제 LAN Vault 삭제·복원(2026-11-29 16:21 스냅샷, 293/293 같음)
2. [ ] 드라이브에 올린 스냅샷의 **링크 공유 끄기**(시험 때 링크 공유로 올림) — 사용자
3. [x] 자동화 여부 — **하지 않는다**(2026-11-29 사용자, 손으로)
4. [ ] 로컬 정리(**지우기 전에 대상을 보여 주고 확인**)
   - PC 1 `deploy/lan/.secrets/appconfig-bundle`(평문 106개) — 복원 시험 뒤 다시 확인(전에 "남겨라")
   - PC 1 다운로드 폴더의 토큰·init JSON, 옛 배포 토큰 파일, `pmart-vault-backups`(드라이브에 올린 뒤)
   - 옛 PC 6 키 묶음·zip, pc2 의 옛 Vault 사본·평문 묶음

## 네이티브 환경(PC 6·새 PC)의 비밀 — 드라이브 링크로 받기 (2026-11-29 사용자 "정본 받는거 구글 드라이브 링크로")
- LAN 은 바꾸지 않는다. 네이티브는 **암호화한 묶음 파일 하나**를 드라이브에서 링크로 받아 `SECRETS_DIR` 에 푼다(지금 네이티브에는 Vault 가 없고 `runtime/up.sh` 가 파일을 읽는다).
- 명령: `deploy/vault/native-secrets.sh` — 이 파일 하나만 있으면 받는 쪽에서도 돈다(bash·openssl·curl·tar).
  ```bash
  # PC 1 (별도 Git Bash 터미널) — 암호 2번 입력
  cd /c/development/pmart-project/pmart-backend
  bash deploy/vault/native-secrets.sh pack deploy/lan/.secrets /c/development/pmart-project/pmart-native-secrets.enc
  # 그 파일을 드라이브에 올리고 "링크가 있는 모든 사용자 — 뷰어"
  # 새 PC — 링크·암호 입력(숨김)
  bash native-secrets.sh fetch D:/pmart-keys
  ```
- 묶음 12개: 토스 2, 카카오 4, 옥토모 1, Firebase 서비스 계정 1, RAG 4. LAN 전용 비밀·`appconfig-bundle` 은 넣지 않는다.
- 암호화: openssl AES-256-CBC, PBKDF2 60만 회. 암호 12자 이상. **암호를 잊으면 열 수 없다**(PC 1 원본에서 다시 만든다).
- **정본의 실제 위치**: 지금 `pack` 은 PC 1 `deploy/lan/.secrets` 에서 만든다 — 값을 고치는 곳은 PC 1 이고 드라이브는 배포용 사본이다. PC 1 원본까지 없애려면 따로 정해야 한다.
- 받은 PC 에는 `SECRETS_DIR` 에 평문 파일이 남는다(지금 `up.sh` 방식). 네이티브 Vault 가 생기면 그쪽에 넣는 것으로 바꾼다.
- 시험(2026-11-29, 가짜 파일): 만들기→받기 12개 일치, 짧은 암호·다른 암호·틀린 암호·폴더 링크·로그인 화면은 중단, 다른 내용의 기존 파일은 덮어쓰지 않음, 임시 폴더 남지 않음. **실제 드라이브 링크로는 시험하지 않았다.**
