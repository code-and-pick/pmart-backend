# PC 1 에서 Vault 운영하기 (2026-11-29)

- 결정: 사용자 2026-11-29 — Vault 운영은 PC 1. 운영 폴더는 A안(pc2 에 Vault 전용 폴더), 실행 방식은 가안(PC 1 에서 ssh 로 pc2 `vault.sh` 를 부름). PMart LAN 배포(render·`lan.sh deploy`)와는 **합치지 않는다**.
- 스크립트: `deploy/vault/vault-pc1.sh`(PC 1) → ssh → `deploy/vault/remote.sh`(pc2) → `deploy/vault/vault.sh`(pc2)
- 관련: ADR-0100(LAN 비밀은 Vault), ADR-0101(config-server 가 Vault 를 함께 읽음), `deploy/vault/README.md` "PC 1 운영" 절

## 구성
| 항목 | 값 |
|---|---|
| Vault 서버 | pc2(192.168.0.34), 컨테이너 `pmart-vault-vault-1`, `https://192.168.0.34:8200`, 공식 이미지 `hashicorp/vault:1.21.4`(우리가 빌드하지 않음) |
| pc2 운영 폴더 | `C:\development\pmart-project\pmart-vault-ops` — pc2 저장소의 main 전용 worktree(분리 HEAD). 개발 폴더 `pmart-backend` 와 분리 |
| PC 1 같은 경로 폴더 | `C:\development\pmart-project\pmart-vault-ops` — PC 1 저장소의 main 전용 worktree(분리 HEAD) + `deploy/vault/tls/`(pc2 와 같은 파일, 해시 확인 2026-11-29). **Vault 를 PC 1 에서 띄우지는 않는다** — pc2 와 같은 판의 운영 파일·인증서를 PC 1 에도 두는 자리. 갱신: `git -C /c/development/pmart-project/pmart-vault-ops fetch origin && git -C … checkout --detach origin/main` |
| 데이터 | named volume `pmart-vault_data`(compose 프로젝트 이름 `pmart-vault` 를 따름 — 폴더를 바꿔도 같다) |
| Git 밖 파일 | 운영 폴더의 `deploy/vault/tls/`(인증서·개인키). `.init/`(init 결과)은 만들자마자 옮기고 지운다 |

## 실행하는 법 (PC 1, Git Bash)
```bash
cd /c/development/pmart-project/pmart-backend
bash deploy/vault/vault-pc1.sh status            # 상태(sealed·버전) + 컨테이너 + 운영 폴더
bash deploy/vault/vault-pc1.sh unseal            # unseal 키 2개(숨김 입력)
bash deploy/vault/vault-pc1.sh setup             # 관리자 토큰 — 정책·마운트·AppRole config-server·감사 로그
bash deploy/vault/vault-pc1.sh snapshot          # 관리자 토큰 — 스냅샷을 pc2 와 PC 1 <pmart-project>/pmart-vault-backups/ 양쪽에
bash deploy/vault/vault-pc1.sh renew             # 갱신할 토큰(관리자·배포 — 32일 안에 한 번)
bash deploy/vault/vault-pc1.sh deployer-token    # 관리자 토큰 — 새 배포 토큰을 PC 1 deploy/lan/.secrets/vault-deployer-token 으로(이전 것 .bak-*, pc2 파일은 지움)
bash deploy/vault/vault-pc1.sh load-appconfig <pc2 묶음 폴더 절대 경로>   # 관리자 토큰 — Vault-only 시험 데이터 적재
bash deploy/vault/vault-pc1.sh up                # 운영 폴더에서 컨테이너 만들기·다시 만들기(다시 만들면 sealed)
bash deploy/vault/vault-pc1.sh start|stop|restart  # 컨테이너만(설정 그대로). 멈췄다 켜면 sealed
bash deploy/vault/vault-pc1.sh logs              # 서버 로그 200줄
bash deploy/vault/vault-pc1.sh audit [N]         # 감사 로그 마지막 N 건 요약(값 없음)
bash deploy/vault/vault-pc1.sh sync              # pc2 운영 폴더를 origin/main 으로(추적 파일이 깨끗할 때만)
```

### 옛 폴더에서 운영 폴더로 옮기기 (한 번)
지금(2026-11-29) 컨테이너는 아직 옛 폴더(pc2 `pmart-backend\deploy\vault`)에서 만든 것이다. 운영 폴더와 `tls/` 복사는 끝났다.
```bash
bash deploy/vault/vault-pc1.sh snapshot   # 관리자 토큰
bash deploy/vault/vault-pc1.sh up         # 운영 폴더 기준으로 다시 만듦(데이터 그대로) → sealed
bash deploy/vault/vault-pc1.sh unseal     # 키 2개
bash deploy/vault/vault-pc1.sh status     # "운영 폴더"가 ...\pmart-vault-ops\deploy\vault 면 끝
```
옛 폴더의 `deploy/vault/`(추적 안 됨)는 지우지 않고 둔다(사용자가 정할 때까지). pc2 개발 폴더에서 `git clean` 을 하면 그 사본이 지워진다.

### 설정이 바뀌었을 때
- 정책(`policies/*.hcl`)만: `sync` → `setup`
- `config/*.hcl`·`compose.yaml`: `sync` → `restart`(또는 `up`) → `unseal`
- 이미지 버전: `compose.yaml` 태그 → `sync` → **pc2 에서 직접** 이미지 받기(아래 주의) → `up` → `unseal`

## 알아두실 점
- **터미널**: Git Bash 기본 창(mintty)·Windows Terminal 의 Git Bash 탭 모두 된다. 토큰·키는 `read -s` 로 터미널(`/dev/tty`)에서 받는다. 입력한 글자가 화면에 보이면 바로 `Ctrl+C` 로 멈추고 Windows Terminal 의 Git Bash 탭으로 다시 한다.
- **이 대화(Claude) 안에서 `!` 로 실행하지 않는다** — 입력값이 대화 기록에 남을 수 있다. 토큰·키는 **따로 연 터미널**에서만.
- **값이 남지 않는다**: 토큰·키는 명령줄 인자·로그·파일·저장소에 두지 않고 ssh 표준입력으로만 pc2 로 간다. `vault-pc1.sh`·`remote.sh` 안에 토큰·키 값은 없다.
- **CR 문제(그래서 `remote.sh` 가 있다)**: pc2 의 ssh 기본 셸(PowerShell)이 표준입력 줄 끝에 CR 을 붙인다. 그대로 넘기면 토큰·키가 한 글자 길어진다(2026-11-29 시험). `remote.sh` 가 CR 을 지운 뒤 `vault.sh` 에 넘긴다. PowerShell 은 명령줄 안의 따옴표·백슬래시도 바꾸므로 명령줄에 셸 코드를 넣지 않고 이 파일을 거친다.
- **unseal 키는 3개, 해제에는 2개**: 초기화 때 3조각을 만들었고(Shamir, `vault.sh` 의 KEY_SHARES=3·KEY_THRESHOLD=2, ADR-0100 결정 8) 그중 **아무 2개**면 풀린다(순서 상관없음). 하나를 잃어도 나머지 둘로 열 수 있고, 하나만 새면 열리지 않는다. `unseal` 은 2개만 묻는다(첫 키에 이미 풀려 있으면 두 번째는 쓰이지 않는다). 세 번째 키는 따로 보관한다.
- **보관 위치(기존 그대로)**: unseal 키·관리자 토큰은 관리자 구글 드라이브. 배포 토큰(pmart-deployer)은 원본과 별도로 PC 1 `deploy/lan/.secrets/vault-deployer-token` 에도 둔다(render 가 쓴다). 링크·값은 대화·문서에 적지 않는다.
- **sealed 가 되는 경우**: 컨테이너를 멈췄다 켜거나(`stop`→`start`, `restart`), 다시 만들거나(`up`), pc2 를 재부팅하면. sealed 동안 config-server 가 비밀을 주지 못해 **서비스가 새로 뜨지 못한다**(이미 떠 있는 것은 그대로). LAN 을 켜기 전에 `status` 로 unsealed 인지 본다.
- **LAN 켜기·끄기와 별개**: `deploy/lan/lan-power.sh` 는 Vault 를 건드리지 않는다(프로젝트 `pmart-lan` 만).
- **ssh 로는 이미지를 새로 받지 못한다**: ssh 세션에서 Docker 자격 증명 저장소가 안 열려 pull 이 실패한다(2026-11-29 pc4 에서 확인). 지금 이미지는 pc2 에 있어 문제없고, 버전을 올릴 때는 pc2 에서 직접 받는다.
- **필요한 것(PC 1)**: Git Bash 의 `ssh`(pc2 는 키 인증 — 비밀번호 안 물음), `python`(상태·감사 로그 표시), 사설 CA `deploy/lan/tls/pmart-lan-root-ca.crt`.
- **스냅샷**: 암호화돼 있어 복원에는 unseal 키가 필요하다. unseal 키와 다른 곳에 보관한다.
