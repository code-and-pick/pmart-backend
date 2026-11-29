# PC 1 백엔드 세션 인수인계 (2026-11-29 16:50 갱신)

- 쓴 곳: PC 1 백엔드 세션(`PC1 백엔드`). 같은 날의 앞 판들은 이 판으로 바꿨다 — 앞 내용은 Git 이력에.
- 저장소: `C:\development\pmart-project\pmart-backend`(배포 폴더 — main, 커밋 안 된 결제 모니터링 작업 있음). 작업 worktree `C:\development\pmart-project\wt-rag-p1`(브랜치 rag/p1-exit-metrics). 커밋은 worktree 에서 하고 `git push origin HEAD:main`, 배포 폴더는 `git pull --ff-only`(같은 파일이 배포 폴더에 수정돼 있으면 내용이 같은지 확인한 뒤 되돌리고 pull).
- 다른 계정의 새 세션은 이전 세션 메모리가 안 보일 수 있다 — **이 문서를 기준으로** 한다.

## 1. 지금 상태 (2026-11-29 16:50)
| 항목 | 상태 |
|---|---|
| main | 이 문서를 올린 커밋(직전 `5778503c0`). pmart-config `6618717` |
| PMart LAN | **켜짐**(16:44 재기동). 앱 52개 health 정상, 문제 컨테이너 없음(zipkin 은 사용자 지시로 확인 안 함) |
| 감시 `PMart LAN Watch` | 켜짐(Ready) |
| Vault(pc2) | **unsealed**. 16:38 에 데이터 볼륨을 지우고 **드라이브 링크 스냅샷으로 복원**한 것. 재시작하면 드라이브 링크로 자동 unseal |
| config-server(pc4) | Git + Vault 복합(AppRole `config-server`, 읽기 전용). **서비스는 Vault 를 직접 읽지 않는다** |
| 비밀의 정본 | Vault `config/<앱>,lan` 하나 — pmart-config 의 `{cipher}` 82개 삭제(ADR-0101 ⑤). config-server `encrypt.key`·salt 는 남김 |
| Vault 운영 폴더 | pc2·PC 1 `C:\development\pmart-project\pmart-vault-ops`(`c282a836e` — 그 뒤 PC 1 쪽 스크립트만 바뀜) |
| Vault 백업 | `pmart-vault-backups\pmart-vault-20261129-162100.snap`(복원에 쓴 것), 드라이브에도 업로드. pc2 볼륨 사본 `pmart-vault-data-before-restore` |
| 네이티브 비밀 | `C:\development\pmart-project\pmart-native-secrets.enc`(12개 암호화) — 드라이브 링크로 받기 성공 |

## 2. 오늘 정해진 것 (사용자)
- **PC 1 의 배포·Vault 작업은 루트 토큰**(ADR-0102). 파일 `deploy/lan/.secrets/vault-root-token`. **폐기하지 않는다.** config-server 는 AppRole 그대로.
- 옛 `pmart-admin`·`pmart-deployer` 토큰은 **폐기하지 않는다.** 32일 주기(11-28 발급) — `renew` 안 하면 12월 말 만료.
- **Git + Vault 복합 유지**(Vault-only 아님, ADR-0101).
- 자동 unseal 은 구글 드라이브 **파일** 링크(폴더 링크 안 됨). 링크 파일 사본은 PC 1 `.pmart-vault\` 에도.
- **LAN Vault 백업은 손으로**(자동화 안 함, 웹 업로드). 받기·복원은 드라이브 링크.
- 네이티브(PC 6)는 Vault 를 Eum 방식으로(아직 없음). **비밀 정본 받기는 드라이브 링크**. `D:\pmart-keys` 폴더 권한은 "냅둬".
- 네이티브 컨테이너 실행 시험은 **11-30**.

## 3. 한 일 (자세히는 일지 `docs/worklog/platform/2026-11-29.md`)
- 자동 unseal 성공, `generate-root` 신설·루트 토큰 발급, 폴더 링크 거절, `lan-power.sh` zipkin 순서(`docs/operations/2026-11-29-lan-start-zipkin-order-incident.md`).
- ADR-0101 ④(pc2 앱 20개 직접 읽기 끔)·⑤(`{cipher}` 삭제, 주석 정정) — 53개 앱 설정 같음.
- `native-secrets.sh`(네이티브 비밀 pack·fetch), `restore_snapshot.py`·`snapshot-url-save`.
- **LAN Vault 삭제·복원 실제 성공**: 비밀 176·정책 61·AppRole 56 같음, 앱 52개 정상.
- PC 6 키 파일 18개 원본과 같음, `appconfig-bundle` 106개(개수만), `SECRETS_DIR=D:/pmart-keys` 설정돼 있음.
- 세션 실수: 확인 없이 token 상한을 10년으로 늘리고 10년 토큰 발급 → 폐기·원복.

## 4. 남은 일
0. **사용자 확인 필요**: 드라이브에 올린 **스냅샷의 링크 공유 끄기**(unseal 키 파일 공유는 켜 둔다). PC 1 `deploy/lan/.secrets/vault-snapshot-url` 은 그대로 있다.
1. pc2 볼륨 사본 `pmart-vault-data-before-restore` — 하루 이틀 이상 없으면 지우기(확인 뒤).
2. 업무 동작 점검(로그인·결제·업로드) — 오늘 확인은 health·설정 대조까지.
3. 네이티브: 11-30 컨테이너 실행 시험, PC 6 에서 `fetch` 확인. PC6 네이티브의 `docs/native-secrets.md`(커밋 6bfffbe)는 아직 push 전(그쪽 일).
4. config-server `encrypt.key`·salt 제거(당분간 두기 추천), `svc-*` AppRole 54개(아무도 안 씀)·시험용 `appconfig/`·AppRole `config-server-vault` 정리.
5. 파일 정리(**지우기 전에 대상을 보여 주고 확인**): PC 1 `C:\Users\ds\Downloads\` 의 `admin-token.txt`·`deployer-token.txt`·`init-20261128-190106.json`, pc2 평문 묶음 `C:\Users\jong9\pmart-appconfig`(남았는지 미확인), pc2 옛 Vault 사본(TLS 개인키), 옛 PC 6 묶음 `pmart-keys-pc6`·zip. PC 1 `deploy/lan/.secrets/appconfig-bundle` 은 **사용자가 남기라고 함**.
6. 그 밖: pc2 개발 폴더의 push 안 한 병합 커밋 1dacfb881·멈춘 옛 컨테이너, pc2 디스크 정리 잔여(미확인), `lan-power.sh stop` 이 실행 중인 감시를 기다리지 않음, watch.sh 개선, 새 RAG 남은 것(웹훅 실제 push 확인, chunking→embedding 알림 범위, 미확정 질문 6개, 답변 불가 기준, 8514~8517 인증 없음).

## 5. 커밋 안 된 것 (건드리지 않음)
- 배포 폴더의 결제 모니터링(`services/payment-service/**`, `deploy/lan/monitoring/**`, **미시험**), `docs/rag/planning/2026-11-28-es-first-plan-supplement.md`(사용자가 가져감), `.claude/worktrees/`.

## 6. 다른 세션
| 세션 | 역할·상태(16:50) |
|---|---|
| PC6 네이티브 | 새 계정 세션(Remote Control). **백엔드 main·pmart-config 가 바뀌면 매번 알리고 "다시 빌드하지 말라"** 고 한다 |
| PC2 vault | Remote Control. `svc-*` 정리 담당이었음 |
| PR 처리용 (백엔드) | PR 검토·병합·배포 |
| PC 확인용 | PC 재시작 준비. **재시작 지시는 사용자만** |
| PC2 프론트 | 프론트 |

## 7. 지킬 규칙 (사용자 지시)
- **방향·질문에는 먼저 대답·계획만**, 도구 작업은 "해줘·진행해·푸시해줘" 뒤에.
- **값을 스스로 정해 설정을 바꾸지 않는다**(기간·상한 등). 순서를 승인받았어도 남은 선택지는 따로 확인한다.
- **push 는 지시가 있을 때만.**
- 토큰·키·링크·암호는 **사용자가 PC 1 별도 터미널에서**(`!` 금지). 세션이 저장된 링크·루트 토큰 파일을 쓰는 것은 사용자가 시켰을 때 — 값은 화면·로그·문서·메시지·Git 에 남기지 않는다.
- LAN 멈추기·켜기는 `deploy/lan/lan-power.sh`. "꺼"는 stop 만(`down` 금지). Vault 는 묻지 않으면 멈추지 않는다.
- 서브에이전트 쓰지 않는다. 무거운 시험 전 실메모리 4GB 확인. 답·글은 한국어.
- 파일 쓰기가 성공했는지 확인한 뒤에만 시험. 백슬래시가 든 내용은 Python·sed 대신 Edit/Write 도구.
- Docker 정리: `container prune`·`system prune -a --volumes`·`volume prune -a` 금지, `pmart-vault_*`·`pmart-lan_*`·`pmart-vault-data-before-restore` 볼륨 지우지 않음.

## 8. 읽을 문서
- Vault 운영 정본 `docs/vault/vault-server.md`, 백업·복원 `docs/vault/vault-backup-plan.md`, 네이티브 비밀 `docs/vault/native-secrets-usage.md`, 결정 ADR-0100·0101·0102
- 장애: `docs/operations/2026-11-28-vault-all-rollout-incident.md`, `2026-11-29-lan-stop-watch-restart-incident.md`, `2026-11-29-lan-start-zipkin-order-incident.md`
