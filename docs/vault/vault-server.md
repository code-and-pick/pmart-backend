# Vault 서버 구성과 운영 (2026-11-29)

- 결정: 사용자 2026-11-29 — Vault 운영은 PC 1. 운영 폴더는 A안(pc2 에 Vault 전용 폴더), 실행 방식은 가안(PC 1 에서 ssh 로 pc2 `vault.sh` 를 부름). PMart LAN 배포(render·`lan.sh deploy`)와는 **합치지 않는다**.
- 스크립트: `deploy/vault/vault-remote.sh`(PC 1) → ssh → `deploy/vault/remote.sh`(pc2) → `deploy/vault/vault.sh`(pc2)
- 관련: ADR-0100(LAN 비밀은 Vault), ADR-0101(config-server 가 Vault 를 함께 읽음), `deploy/vault/README.md` "PC 1 운영" 절

## 구성
| 항목 | 값 |
|---|---|
| Vault 서버 | pc2(192.168.0.34), 컨테이너 `pmart-vault-vault-1`, `https://192.168.0.34:8200`, 공식 이미지 `hashicorp/vault:1.21.4`(우리가 빌드하지 않음) |
| pc2 운영 폴더 | `C:\development\pmart-project\pmart-vault-ops` — pc2 저장소의 main 전용 worktree(분리 HEAD). 개발 폴더 `pmart-backend` 와 분리 |
| PC 1 같은 경로 폴더 | `C:\development\pmart-project\pmart-vault-ops` — PC 1 저장소의 main 전용 worktree(분리 HEAD) + `deploy/vault/tls/`(pc2 와 같은 파일, 해시 확인 2026-11-29). **Vault 를 PC 1 에서 띄우지는 않는다** — pc2 와 같은 판의 운영 파일·인증서를 PC 1 에도 두는 자리. 갱신: `git -C /c/development/pmart-project/pmart-vault-ops fetch origin && git -C … checkout --detach origin/main` |
| 데이터 | named volume `pmart-vault_data`(컨테이너 `/vault/file`, Raft. compose 프로젝트 이름 `pmart-vault` 를 따름 — 폴더를 바꿔도 같다). 감사 로그는 `pmart-vault_logs`(`/vault/logs/audit.log`) |
| 이미지 | HashiCorp 공식 `hashicorp/vault:1.21.4`(Docker Hub). **우리가 빌드·push 하지 않는다** — 버전은 `compose.yaml` 태그로만 |
| AppRole config-server | 정책 `config-server-read`(`config/data/*` 읽기만), 토큰 1h·최대 24h, **secret-id 만료 없음**(아래), IP 묶음 없음 |
| Git 밖 파일 | 운영 폴더의 `deploy/vault/tls/`(인증서·개인키). `.init/`(init 결과)은 만들자마자 옮기고 지운다 |

## 실행하는 법 (PC 1, Git Bash)
```bash
cd /c/development/pmart-project/pmart-backend
bash deploy/vault/vault-remote.sh status            # 상태(sealed·버전) + 컨테이너 + 운영 폴더
bash deploy/vault/vault-remote.sh unseal            # unseal 키 2개(숨김 입력)
bash deploy/vault/vault-remote.sh setup             # 관리자 토큰 — 정책·마운트·AppRole config-server·감사 로그
bash deploy/vault/vault-remote.sh snapshot          # 관리자 토큰 — 스냅샷을 pc2 와 PC 1 <pmart-project>/pmart-vault-backups/ 양쪽에
bash deploy/vault/vault-remote.sh renew             # 갱신할 토큰(관리자·배포 — 32일 안에 한 번)
bash deploy/vault/vault-remote.sh deployer-token    # 관리자 토큰 — 새 배포 토큰을 PC 1 deploy/lan/.secrets/vault-deployer-token 으로(이전 것 .bak-*, pc2 파일은 지움)
bash deploy/vault/vault-remote.sh load-appconfig <pc2 묶음 폴더 절대 경로>   # 관리자 토큰 — Vault-only 시험 데이터 적재
bash deploy/vault/vault-remote.sh up                # 운영 폴더에서 컨테이너 만들기·다시 만들기(다시 만들면 sealed)
bash deploy/vault/vault-remote.sh start|stop|restart  # 컨테이너만(설정 그대로). 멈췄다 켜면 sealed
bash deploy/vault/vault-remote.sh logs              # 서버 로그 200줄
bash deploy/vault/vault-remote.sh audit [N]         # 감사 로그 마지막 N 건 요약(값 없음)
bash deploy/vault/vault-remote.sh sync              # pc2 운영 폴더를 origin/main 으로(추적 파일이 깨끗할 때만)
```

### 관리자 토큰 작업 — setup 과 appconfig 넣기 (2026-11-29 12:44 사용자 실행 — 끝남)
`vault-remote.sh` 의 옛 이름은 `vault-pc1.sh`(같은 스크립트, 2026-11-29 이름만 바꿈 — 옛 이름 파일은 없다).
PC 1 의 **별도 Git Bash 터미널**에서, 이 순서로(setup 이 관리자 정책에 `appconfig/` 권한을 넣으므로 먼저):
```bash
cd /c/development/pmart-project/pmart-backend
bash deploy/vault/vault-remote.sh setup
bash deploy/vault/vault-remote.sh load-appconfig C:/Users/jong9/pmart-appconfig/appconfig-bundle
```
- `setup`(관리자 토큰 1번) — appconfig 권한만이 아니다:
  - **정책 다시 등록**(`policies/*.hcl` 5개 — `pmart-admin`·`config-server-read`·`pmart-deployer`·`pmart-ops-read`·`pmart-read`). 이 중 `pmart-admin` 에 **`appconfig/` 권한(PR #570)** — 관리자 토큰으로 appconfig 마운트를 만들고 쓸 수 있게
  - **AppRole `config-server` 설정 갱신** — secret-id **만료 없음**(`secret_id_ttl=0`), 토큰 1h·최대 24h
  - `pmart/`·`config/` 마운트·approle 인증·감사 로그는 있으면 확인만
- `load-appconfig`(관리자 토큰 1번) — appconfig 쪽 나머지:
  - KV v2 마운트 `appconfig/`, 정책 `config-server-vault-only`(`appconfig/data/*` 읽기만), AppRole `config-server-vault`(만료 없음)
  - 시험 데이터 106 경로를 넣고 다시 읽어 묶음과 대조(끝에 "확인: 106/106")
- 2026-11-29 실행 기록(감사 로그): setup 12:44:03 KST(정책 5·AppRole config-server 갱신), load-appconfig 12:44:23~12:45:29(마운트·정책·AppRole config-server-vault, create 106·read 106).
- 끝나면 비밀이 든 묶음 두 곳을 지운다: pc2 `C:\Users\jong9\pmart-appconfig`, PC 1 `deploy/lan/.secrets/appconfig-bundle`.

### 옛 폴더에서 운영 폴더로 옮기기 (한 번 — 2026-11-29 11:54 끝남)
스냅샷 `pmart-vault-20261129-115440.snap`(pc2·PC 1) → `up` → `unseal` → 운영 폴더가 `pmart-vault-ops` 인 것 확인. 옛 폴더(pc2 `C:\development\pmart-project\pmart-backend\deploy\vault`)는 지우지 않고 둠(TLS 개인키 있음). 다시 할 때의 순서:
```bash
bash deploy/vault/vault-remote.sh snapshot   # 관리자 토큰
bash deploy/vault/vault-remote.sh up         # 운영 폴더 기준으로 다시 만듦(데이터 그대로) → sealed
bash deploy/vault/vault-remote.sh unseal     # 키 2개
bash deploy/vault/vault-remote.sh status     # "운영 폴더"가 ...\pmart-vault-ops\deploy\vault 면 끝
```
옛 폴더의 `deploy/vault/`(추적 안 됨)는 지우지 않고 둔다(사용자가 정할 때까지). pc2 개발 폴더에서 `git clean` 을 하면 그 사본이 지워진다.

### 설정이 바뀌었을 때
- 정책(`policies/*.hcl`)만: `sync` → `setup`
- `config/*.hcl`·`compose.yaml`: `sync` → `restart`(또는 `up`) → `unseal`
- 이미지 버전: `compose.yaml` 태그 → `sync` → **pc2 에서 직접** 이미지 받기(아래 주의) → `up` → `unseal`

## 알아두실 점
- **터미널**: Git Bash 기본 창(mintty)·Windows Terminal 의 Git Bash 탭 모두 된다. 토큰·키는 `read -s` 로 터미널(`/dev/tty`)에서 받는다. 입력한 글자가 화면에 보이면 바로 `Ctrl+C` 로 멈추고 Windows Terminal 의 Git Bash 탭으로 다시 한다.
- **이 대화(Claude) 안에서 `!` 로 실행하지 않는다** — 입력값이 대화 기록에 남을 수 있다. 토큰·키는 **따로 연 터미널**에서만.
- **값이 남지 않는다**: 토큰·키는 명령줄 인자·로그·파일·저장소에 두지 않고 ssh 표준입력으로만 pc2 로 간다. `vault-remote.sh`·`remote.sh` 안에 토큰·키 값은 없다.
- **CR 문제(그래서 `remote.sh` 가 있다)**: pc2 의 ssh 기본 셸(PowerShell)이 표준입력 줄 끝에 CR 을 붙인다. 그대로 넘기면 토큰·키가 한 글자 길어진다(2026-11-29 시험). `remote.sh` 가 CR 을 지운 뒤 `vault.sh` 에 넘긴다. PowerShell 은 명령줄 안의 따옴표·백슬래시도 바꾸므로 명령줄에 셸 코드를 넣지 않고 이 파일을 거친다.
- **unseal 키는 3개, 해제에는 2개**: 초기화 때 3조각을 만들었고(Shamir, `vault.sh` 의 KEY_SHARES=3·KEY_THRESHOLD=2, ADR-0100 결정 8) 그중 **아무 2개**면 풀린다(순서 상관없음). 하나를 잃어도 나머지 둘로 열 수 있고, 하나만 새면 열리지 않는다. `unseal` 은 2개만 묻는다(첫 키에 이미 풀려 있으면 두 번째는 쓰이지 않는다). 세 번째 키는 따로 보관한다.
- **PC 1 운영은 루트 토큰(2026-11-29, ADR-0102)**: PC 1 `deploy/lan/.secrets/vault-root-token`(git 제외)을 render 와 Vault 작업이 읽는다. 폐기하지 않는다. 아래 명령 표의 "관리자 토큰" 자리에 루트 토큰을 넣어도 된다.
- **보관 위치**: unseal 키는 관리자 구글 드라이브. 옛 관리자(`pmart-admin`)·배포(`pmart-deployer`) 토큰은 폐기하지 않았지만 평소에 쓰지 않는다(32일 안에 `renew` 하지 않으면 만료). 링크·값은 대화·문서에 적지 않는다.
- **자동 unseal 링크 파일**: pc2 `.pmart-vault\unseal-keys-url` 과 같은 사본이 PC 1 `C:\development\pmart-project\.pmart-vault\` 에도 있다(2026-11-29 사용자). **파일 링크만** 된다 — 폴더 링크를 넣으면 `키를 못 받음` 으로 실패했다(2026-11-29). 그 뒤 `unseal-url-save` 가 폴더 링크·파일 링크가 아닌 주소를 저장 전에 거절한다(pc2 쪽 `vault.sh` 의 검사는 `vault-remote.sh sync` 뒤에 적용). 파일 링크로 실제 드라이브에서 자동 unseal 확인(14:18).
- **sealed 가 되는 경우**(자동 unseal 키 파일이 없을 때 — 아래 "자동 unseal" 절): 컨테이너를 멈췄다 켜거나(`stop`→`start`, `restart`), 다시 만들거나(`up`), pc2 를 재부팅하면. sealed 동안 config-server 가 비밀을 주지 못해 **서비스가 새로 뜨지 못한다**(이미 떠 있는 것은 그대로). LAN 을 켜기 전에 `status` 로 unsealed 인지 본다.
- **LAN 켜기·끄기와 별개**: `deploy/lan/lan-power.sh` 는 Vault 를 건드리지 않는다(프로젝트 `pmart-lan` 만).
- **ssh 로는 이미지를 새로 받지 못한다**: ssh 세션에서 Docker 자격 증명 저장소가 안 열려 pull 이 실패한다(2026-11-29 pc4 에서 확인). 지금 이미지는 pc2 에 있어 문제없고, 버전을 올릴 때는 pc2 에서 직접 받는다.
- **필요한 것(PC 1)**: Git Bash 의 `ssh`(pc2 는 키 인증 — 비밀번호 안 물음), `python`(상태·감사 로그 표시), 사설 CA `deploy/lan/tls/pmart-lan-root-ca.crt`.
- **스냅샷**: 암호화돼 있어 복원에는 unseal 키가 필요하다. unseal 키와 다른 곳에 보관한다.

## secret-id 만료 없음과 쌓이는 곳
- 2026-11-29 사용자: 지금 같은 LAN 서버 구조를 다시 못 갖출 수 있어 "90일 안에 재배포" 전제를 둘 수 없다 → config-server(그리고 시험용 config-server-vault) AppRole 의 `secret_id_ttl=0`(커밋 780676f42, 처음 #569 는 90일). AppRole·읽기 전용은 그대로, 루트 토큰은 쓰지 않는다(Eum 은 루트 토큰 `eum-root` 하나·만료 없음).
- **쌓이는 때 = secret-id 를 새로 발급할 때**: LAN 은 render·`lan.sh deploy`(PC 4)마다. 컨테이너 재시작·`docker start`·`lan-power.sh start`·감시의 `lan.sh restart` 는 이미 받은 것을 다시 쓰므로 쌓이지 않는다.
- **쌓이는 곳 = Vault 서버 데이터 볼륨 `pmart-vault_data`**(Raft). 원값이 아니라 HMAC·메타데이터, 하나에 수백 바이트. 스냅샷에도 들어가 복원하면 같이 온다. 감사 로그에는 발급 기록(HMAC)만. PC 4 config-server 비밀 폴더에는 지금 쓰는 1개만(배포마다 덮어씀).
- 정리: 관리자 토큰으로 `auth/approle/role/config-server/secret-id-accessor/list` → 안 쓰는 것 `secret-id-accessor/destroy`. 하나가 새면 바로 지운다.
- 관리자·배포 토큰(`pmart-admin`·`pmart-deployer`)은 별개 — 32일 주기, `renew` 로 늘린다. 2026-11-29 부터 평소에는 루트 토큰을 쓴다(ADR-0102). secret-id 발급·폐기도 루트 토큰으로 된다.

## 네이티브 환경(PC 6)에서
- Vault 는 Go 실행 파일이라 GraalVM 네이티브 대상이 아니다 — **공식 이미지를 그대로 받아 띄운다**(태그 대신 digest 고정 권장). 같은 `compose.yaml`(config·리스너·policies·데이터·감사 로그 볼륨).
- 데이터: LAN 스냅샷 복원 → 기존 unseal 키(3개 중 아무 2개)로 풀리고 비밀·정책·AppRole 이 그대로. 새로 시작하면 init → setup → 비밀 넣기.
- 같은 PC·같은 Docker 네트워크면 내부 주소(`http://vault:8200`) 가능, 밖으로 열 때만 그 PC 주소로 인증서 새로(지금 인증서는 192.168.0.34 용). config-server 는 주소만 바꾼다. 같은 PC 면 `vault-remote.sh` 대신 `vault.sh` 를 직접.
- 기동 스크립트가 기동마다 secret-id 를 새로 발급하면 기동마다 쌓인다 — 피한다. 네이티브 쪽 정리: pmart-native `docs/vault.md`(네이티브 세션, 2026-11-29).

## 자동 unseal (Eum 방식, 2026-11-29 사용자 "eum 방식으로 해")
- **왜**: unseal 은 마스터 키를 Vault **메모리에만** 올리는 동작이라, 재부팅·`docker restart`·`stop`→`start`·`up` 때마다 다시 sealed 가 된다(데이터는 그대로). 2026-11-29 pc2 재시작(12:50) 뒤 실제로 sealed 였다.
- **방식(Eum 과 같음)**: 컨테이너 시작 스크립트 `deploy/vault/entrypoint-unseal.sh`(compose `entrypoint`)가 공식 이미지의 원래 시작 스크립트(`docker-entrypoint.sh`)로 서버를 띄운 뒤, 키 파일이 있으면 **컨테이너가 시작될 때마다** 스스로 푼다.
- **Eum 과 다른 점**: Eum 은 키를 Vault 데이터 폴더(`/vault/data/keys.txt`)에 함께 둔다 — 우리는 **저장소·데이터 볼륨·스냅샷 폴더 밖**에 따로 두고 컨테이너에는 읽기 전용으로만 붙인다. 키는 **2개만**(해제 기준) — 3번째는 관리자 구글 드라이브에만. 키는 명령줄 인자가 아니라 `vault write sys/unseal -` 표준입력 JSON 으로 넘겨 프로세스 목록에 보이지 않는다.
- **키 파일 위치**: pc2 `C:\development\pmart-project\.pmart-vault\unseal-keys`(한 줄에 키 하나, 2줄). compose 는 `${VAULT_UNSEAL_DIR:-../../../.pmart-vault}` 를 `/vault/unseal` 에 읽기 전용으로. 폴더가 없으면 Docker 가 빈 폴더를 만들고 자동 unseal 을 건너뛴다(로그 `[auto-unseal] 키 파일 없음`).
- **권한(NTFS ACL)**: `C:\development\pmart-project` 는 C 드라이브 루트에서 물려받아 **모든 로그인 사용자가 수정**할 수 있다(2026-11-29 pc2 확인). 그래서 `.pmart-vault` 는 상속을 끊고 그 PC 사용자(jong9)·SYSTEM 만 남긴다(`unseal-keys-save` 가 `icacls … /inheritance:r /grant:r` 로 한다).
- **위험(받아들인 것)**: 그 PC 사용자·관리자 권한이 있는 사람, 디스크를 가져간 사람은 키를 읽을 수 있다. 같은 `pmart-project` 폴더 아래 스냅샷(`pmart-vault-backups`)이 있어 **이 폴더를 통째로 복사·압축·공유하지 않는다**(키+스냅샷 = Vault 전체).
- **설정하는 법**(PC 1 별도 Git Bash 터미널, 키 2개 숨김 입력):
  ```bash
  cd /c/development/pmart-project/pmart-backend
  bash deploy/vault/vault-remote.sh sync               # pc2 운영 폴더에 새 compose·entrypoint
  bash deploy/vault/vault-remote.sh unseal-keys-save   # 키 2개 → pc2 키 파일(권한 설정)
  bash deploy/vault/vault-remote.sh up                 # 새 entrypoint 로 다시 만듦 → 스스로 풀려야 한다
  bash deploy/vault/vault-remote.sh status             # Vault(pc2): unsealed
  bash deploy/vault/vault-remote.sh logs | grep auto-unseal   # [auto-unseal] unsealed
  ```
- **시험(2026-11-29 PC 1 임시 Vault 1.21.4)**: `docker restart`·`stop`→`start` 둘 다 자동 unsealed, 키 파일 CRLF·키 1·3 조합도 됨, 프로세스 목록에 키 없음, 멈추기 신호에 정상 종료. `vault operator unseal` 은 표준입력을 받지 않아(터미널 필요) 인자 대신 `vault write sys/unseal -` 를 쓴다.
- 키를 바꾸면(rekey) 키 파일도 `unseal-keys-save` 로 다시 쓴다. 자동 unseal 을 끄려면 키 파일을 지우면 된다(다음 시작부터 손으로 unseal).

## 자동 unseal — 구글 드라이브 링크 (LAN, 2026-11-29 사용자 "unseal 키를 로컬 말고 구글드라이브 링크로")
- **방식**: `entrypoint-unseal.sh` 가 시작할 때 pc2 `C:\development\pmart-project\.pmart-vault\unseal-keys-url`(링크 한 줄)을 읽어 **구글 드라이브 공유 링크에서 키 파일을 내려받아** 푼다. 키는 메모리에서만 쓰고 디스크에 저장하지 않는다. pc2 에는 키가 아니라 링크만 있다. 링크 파일이 있으면 로컬 키 파일(`unseal-keys`)보다 먼저 쓴다.
- **드라이브 파일 형식**: 그대로 써도 된다 — 키만 든 텍스트든 init 결과 JSON 이든, 안에서 unseal 키(b64 44자, 끝에 `=` 없음)를 찾아 쓴다(hex 키·root 토큰 `hvs.…` 은 무시). 키가 3개 다 있어도 된다(2개로 풀리면 멈춤).
- **링크 형식**: `https://drive.google.com/file/d/<ID>/view…`·`…open?id=<ID>`·`…uc?id=<ID>` — 직접 내려받기 주소(`uc?export=download&id=<ID>`)로 바꿔 받는다.
- **사용자가 할 일**(한 번):
  1. 구글 드라이브에서 키 파일의 공유를 **"링크가 있는 모든 사용자 — 뷰어"** 로 바꾸고 링크를 복사한다(이 대화에 붙이지 않는다).
  2. PC 1 별도 Git Bash 터미널: `cd /c/development/pmart-project/pmart-backend && bash deploy/vault/vault-remote.sh unseal-url-save` → 링크를 붙여 넣는다(숨김 입력, `https://drive.google.com/…` 만 받음).
- **적용**: `vault-remote.sh sync` → `unseal-url-save` → `up`(새 시작 스크립트로 다시 만듦) → `status`·`logs`(`[auto-unseal] unsealed (구글 드라이브 링크)`).
- **시험(2026-11-29 PC 1 임시 Vault, 링크는 컨테이너 웹 서버로 흉내 — 실제 드라이브 접속 시험은 자동 권한 검사로 막혀 못 함)**: init 결과 JSON 을 링크로 받아 자동 unsealed / 링크가 안 될 때 sealed 로 두고 다시 시도 / 링크가 돌아오면 같은 컨테이너가 스스로 풂 / 프로세스 목록에 키 없음 / 드라이브 링크 두 형식 변환. Vault 이미지에 https 용 `ssl_client`·CA 인증서가 있다(busybox wget).

### 알아두실 점 (드라이브 링크 방식)
- **인터넷·구글 드라이브가 안 되면 자동 unseal 이 실패한다** — Vault 는 sealed 로 남고 3분 동안 다시 시도한 뒤 멈춘다. 그때는 손으로 `vault-remote.sh unseal`. sealed 동안 config-server 가 비밀을 주지 못해 서비스가 새로 뜨지 못한다.
- **링크 주소를 아는 사람은 누구나 키를 받을 수 있다**("링크가 있는 모든 사용자"). 개발·공부 환경이라 받아들인 위험. 링크는 키처럼 다룬다 — 대화·문서·메시지·스크린샷에 남기지 않는다. 새면 드라이브에서 공유를 끄거나 파일을 바꾸고(새 링크) 필요하면 rekey.
- 비공개 공유("특정 사용자만")는 로그인이 필요해 이 방식으로는 받을 수 없다.
- pc2 에 남는 것은 링크 파일뿐(`.pmart-vault\unseal-keys-url`, 그 PC 사용자·SYSTEM 만). 같은 폴더 아래 스냅샷이 있으므로 `pmart-project` 폴더를 통째로 복사·공유하지 않는다.
- 자동 unseal 을 끄려면 링크 파일(과 로컬 키 파일)을 지운다 — 다음 시작부터 손으로 unseal.

### init 을 자주 하는 구조에 대해 (2026-11-29 정리)
- 정석은 **init 한 번 + 데이터 유지 + 재시작 때 unseal 만**(운영은 KMS·HSM·Transit auto-unseal). LAN 은 이 구조 — 정본이 Vault 안이라 다시 init 하지 않고 unseal 키만 링크에서 받는다.
- 매번 새로 init·원본 재주입은 개발·시험용(`vault server -dev`, Testcontainers). Eum 은 init 한 번 + `keys.txt`(로컬) + **매번 로컬 평문 JSON(`docker-compose/vault/file/`)으로 다시 채움** — 정본은 파일이다.
- 네이티브(PC 6, 개발용)는 Eum 방식(또는 매번 새로 init)이 자연스럽다 — 원본 비밀 파일을 그 PC 에 둔다. 사용자 방향: LAN 은 드라이브 링크, 네이티브는 Eum 쪽.
