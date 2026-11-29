# PC 1 백엔드 세션 인수인계 (2026-11-29 오후 — 새 계정 세션용)

- 쓴 곳: PC 1 백엔드 세션(`PC1 백엔드`). 사용자가 PC 1~5 를 직접 재시작한 뒤 **다른 계정의 새 세션**이 이어받는다.
- 저장소: `C:\development\pmart-project\pmart-backend`(배포 폴더 — main, 커밋 안 된 결제 모니터링 작업이 있음 — 아래). 작업 worktree `C:\development\pmart-project\wt-rag-p1`(브랜치 rag/p1-exit-metrics, origin/main 과 같음). 커밋은 worktree 에서 하고 `git push origin HEAD:main`, 배포 폴더는 `git pull --ff-only`.
- 이 세션의 메모리(`~/.claude-a/projects/…/memory`)는 계정이 다르면 안 보일 수 있다 — **이 문서와 아래 규칙을 기준으로** 한다.

## 1. 지금 상태 (재시작 직전, 2026-11-29 ~14시 KST)
| 항목 | 상태 |
|---|---|
| PMart LAN 컨테이너(compose 프로젝트 `pmart-lan`) | **전 PC 멈춤**(삭제 아님, `deploy/lan/lan-power.sh stop` 으로 의존 역순). 재시작 뒤에도 멈춘 그대로(손으로 멈춘 것은 안 켜짐) |
| PC 1 예약 작업 `PMart LAN Watch`(5분마다 watch.sh) | **사용 안 함(Disabled)** — 켜져 있으면 멈춘 컨테이너를 장애로 보고 다시 켠다. `lan-power.sh start` 가 끝날 때 다시 켠다 |
| Vault(pc2 `pmart-vault-vault-1`) | **sealed**(2026-11-29 13:3x `up` 뒤 드라이브 링크 자동 unseal 실패 — 아래 2-1). 재시작하면 어차피 sealed. 손으로 풀기: PC 1 별도 Git Bash 터미널 `bash deploy/vault/vault-remote.sh unseal`(키 2개) |
| Vault 운영 폴더 | pc2 `C:\development\pmart-project\pmart-vault-ops`(main 전용 worktree, 분리 HEAD, `tls/` 복사됨). PC 1 같은 경로에도 같은 판 + `tls/`(보관용, Vault 를 PC 1 에서 띄우지 않음) |
| config-server | ADR-0101 ③ 적용 — `git,vault`(Git + Vault `config/` 복합). 서비스는 Vault 를 모른다. pc2 앱 20개는 아직 Vault 직접 읽기도 켜져 있음(`deploy/lan/vault-apps.conf`) |
| 디스크 정리 | PC 2: TEMP·Gradle(C 55→88GB, 잠긴 TEMP 6GB·Gradle 5.5GB 남음 → 재시작 뒤 지움). PC 3: TEMP·Gradle·Docker 정리·vhdx 압축(C 14→37GB, Docker Desktop 꺼진 채). PC 4·5 는 `PC 확인용` 세션에 넘김 |

## 2. 하던 일과 다음
### 2-1. Vault 자동 unseal — 구글 드라이브 링크 (LAN) — **막혀 있음**
- 구현·push 됨(5686302b6): `deploy/vault/entrypoint-unseal.sh`(compose entrypoint)가 켜질 때 pc2 `C:\development\pmart-project\.pmart-vault\unseal-keys-url`(링크 한 줄)에서 키 파일을 받아 메모리에서만 써서 푼다. 없으면 로컬 `unseal-keys`, 둘 다 없으면 손으로. `vault-remote.sh unseal-url-save` 로 링크 저장(사용자가 저장함, 85 bytes).
- **실패 원인(가능성 높음)**: 사용자가 넣은 것은 **폴더 링크**(관리자 토큰·init JSON 이 든 드라이브 폴더). 스크립트는 **파일 링크**(`drive.google.com/file/d/<ID>`)만 받는다. 원인 확인 명령은 자동 권한 검사가 막았다(링크·키 노출 위험) — 링크 내용을 세션이 열지 않는다.
- 사용자 방향(이 세션 마지막 대화): **Eum 처럼 드라이브 폴더에서 키와 관리자(루트) 토큰을 둘 다 받아 쓴다**. 할 일(사용자 확인 뒤):
  1. 시작 스크립트에 **폴더 링크 지원**(공개 폴더 목록 → 파일들 → init JSON 에서 unseal 키, 토큰 파일에서 루트 토큰) + 켤 때 **자동 setup**(정책·AppRole·마운트).
  2. **루트 토큰으로**(사용자 "루트 토큰으로 만들어야해"): 지금은 루트 폐기 상태 → `vault operator generate-root`(unseal 키 2개 + OTP)로 새 루트 토큰. 새 명령 `vault-remote.sh generate-root` 를 만들고 결과는 화면에 내지 않고 PC 1 `deploy/lan/.secrets/vault-root-token` 파일 → 사용자가 드라이브 폴더로. 시험은 먼저 PC 1 임시 Vault 로.
  3. 배포 토큰: 루트로 새로(권한 `pmart-deployer` 유지, 아주 긴 주기) 또는 루트로 — **사용자 답 기다림**. 옛 `pmart-admin`·배포 토큰 폐기, ADR-0100 결정 8·문서 갱신.
  - 알아둘 것: 폴더를 "링크가 있는 모든 사용자"로 두면 관리자(루트) 토큰도 링크 아는 누구에게나 열린다 — 사용자는 개발 환경이라 받아들이는 쪽. 관리자 토큰(`pmart-admin`)·배포 토큰은 지금 **32일 주기**(renew 안 하면 만료) — 사용자 결정: 만료 없게(나안).
- 사용자 개념 정리(맞다고 확인): "Eum 방식" = 서비스가 Vault 를 아는 것만 빼고 Eum 구조(한 PC·같은 네트워크, init 한 번, 키·루트 토큰 로컬 파일, 켤 때 자동 unseal, 원본 파일로 재주입) — 네이티브(제한된 로컬 환경)에 맞는 구조. **LAN 은 드라이브 링크, 네이티브는 Eum 쪽.**

### 2-2. config-server Vault-only 시험 (목표 구조 — 사용자 "Vault 만(Eum 그대로)")
- 준비 끝: `appconfig/` 마운트에 106 경로(setup·load-appconfig 2026-11-29 12:44, 대조 106/106·정책 범위 403 확인), 시험 AppRole `config-server-vault`(만료 없음), 스크립트 `deploy/lan/checks/appconfig/`(`cs_vault_test.sh up|status|down` — pc4 :8889, `compare.py` — :8888 과 전 앱 대조), IT `ConfigServerVaultOnlyIT`(경로 순서 = Git).
- 다음(LAN 을 켠 뒤, 사용자 지시): :8889 기동 → 전 앱 대조 → 앱 한두 개 붙여 재기동 → 새 ADR(Vault-only) → ADR-0101 ④(vault-apps.conf 서비스 줄 비우기)·⑤({cipher} 삭제)·`svc-*` AppRole 54개 정리 재검토.

### 2-3. 그 밖
- LAN 켜기: `bash deploy/lan/lan-power.sh start`(9→1 단계, 단계마다 healthy 대기, config-server health 200 — **Vault unsealed 먼저**, 끝나면 감시 다시 켬).
- pc2 남은 것: 옛 Vault 사본 `C:\development\pmart-project\pmart-backend\deploy\vault`(TLS 개인키 — 지우지 않음, 사용자 결정 전, pc2 개발 폴더에서 `git clean` 금지), 개발 폴더 브랜치 `backoffice/customer-list-segments` 에 병합 커밋 1dacfb881(push 안 함, main 보다 뒤 — 정리 결정 전), 멈춘 옛 컨테이너 12개(그 PC 사용자 것).
- PC 1 `deploy/lan/.secrets/appconfig-bundle`(비밀 평문 106 파일) — **사용자가 남기라고 함**(Git 제외).
- 네이티브 쪽 사용자 결정 대기: 로컬 profile 을 새로 둘지, 지금 profile 에 빠진 서비스만 보탤지(pmart-native `docs/compose-profiles.md` §3-1).
- 작은 일: watch.sh 개선(의도적 정지 표시 파일, 로그 날짜 안 찍힘), `lan-power.sh --with-vault` 여부.
- 새 RAG 남은 것: 실제 push 로 웹훅 확인, chunking→embedding 알림 범위, 미확정 질문 6개, 답변 불가 기준, 8514~8517 포트 인증 없음.
- 커밋 안 된 것(건드리지 않음): 배포 폴더의 결제 모니터링(`services/payment-service/**`, `deploy/lan/monitoring/**`, 미시험), 기획 문서 2개(사용자가 가져감).

## 3. 오늘(11-28~29) 남긴 문서
- 장애: `docs/operations/2026-11-28-vault-all-rollout-incident.md`(AppRole CIDR + Docker Desktop NAT), `docs/operations/2026-11-29-lan-stop-watch-restart-incident.md`(순서 없이 멈춤·감시가 다시 켬·쓰기 실패한 채 시험)
- 결정·계획: ADR-0101(config-server Git + Vault, 경위·정정 포함), `docs/operations/2026-11-28-vault-eum-comparison-and-config-server-plan.md`(Eum 비교 — 정정: Eum config-server 는 Vault 만)
- Vault 운영 정본: **`docs/vault/vault-server.md`**(구성·vault-remote.sh 명령·setup/appconfig·secret-id 만료 없음과 쌓이는 곳·자동 unseal(로컬 키 파일·드라이브 링크)·알아두실 점·init 구조·네이티브)
- 스크립트: `deploy/vault/vault-remote.sh`(PC 1 → ssh → pc2 `remote.sh` → `vault.sh`; 옛 이름 vault-pc1.sh), `deploy/lan/lan-power.sh`, `deploy/vault/entrypoint-unseal.sh`
- 일지: `docs/worklog/platform/2026-11-29.md`(오전까지 — 오후 일은 이 문서)

## 4. 다른 세션
| 세션 | 역할·상태 |
|---|---|
| PC2 백엔드 (vault 서버) | 11-28 Vault 를 만든 세션. 운영은 PC 1 로 넘어옴(아직 정식 역할 정리 안 함). `svc-*` AppRole 정리는 그쪽이 하기로 했었음 |
| 네이티브 세션(PC 6) | **곧 다른 계정 새 세션으로 바뀜** — 새 주소를 사용자에게 받는다. 남긴 것: pmart-native `docs/vault.md`, `docs/pc6-setup.md` §4-1(기동 순서·Vault 방향), `docs/compose-profiles.md` §3-1(기능별 조합), 인수인계 `docs/handover/2026-11-29-account.md`. **main 업데이트는 매번 알리고 "다시 빌드하지 말라"고 한다**(사용자가 모아서 빌드). 마지막 알림: 5686302b6 |
| PC 확인용 | PC 재시작 준비 인계받음(PC 4·5 정리, 재시작 뒤 확인). **재시작 지시는 사용자만** |
| PR 처리용 (백엔드) | PR 검토·병합·배포(#569·#570 병합함) |
| PC1 프론트 | 웹 local 프록시(PMART_GATEWAY) 끝 |

## 5. 지킬 규칙 (사용자 지시 — 이 세션에서 다시 확인된 것)
- **방향·질문에는 먼저 대답·계획만**, 도구 작업은 "해줘·진행해·푸시해줘" 뒤에(2026-11-29 두 번 지적).
- **push 는 지시가 있을 때만**(PC 1 은 main 에 직접). 자동 권한 검사가 지시 없는 push 를 막는다.
- LAN 멈추기·켜기는 **의존 순서**로 — `lan-power.sh`. Vault 는 묻지 않으면 멈추지 않는다.
- 토큰·키·링크는 **사용자가 PC 1 별도 터미널에서**(대화의 `!` 금지). 화면·로그·문서·메시지·Git 에 값을 남기지 않는다.
- 서브에이전트(Agent·Workflow·fork) 쓰지 않는다. 무거운 시험 전 실메모리 4GB 확인.
- 파일 쓰기가 성공했는지 확인한 뒤에만 시험을 돌린다. 경로에 백슬래시가 든 내용은 Python·sed 대신 Edit 도구로(11-29 두 번 깨짐).
- Docker 정리: `container prune`·`system prune -a --volumes`·`volume prune -a` 금지, `pmart-vault_*`·`pmart-lan_*` 볼륨 지우지 않음.
