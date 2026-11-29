# PC 1 백엔드 세션 인수인계 (2026-11-29 15:24 갱신)

- 쓴 곳: PC 1 백엔드 세션(`PC1 백엔드`). 같은 날 오후의 앞 판(LAN 멈춤·Vault sealed)은 이 판으로 바꿨다 — 앞 내용은 Git 이력에.
- 저장소: `C:\development\pmart-project\pmart-backend`(배포 폴더 — main, 커밋 안 된 결제 모니터링 작업 있음). 작업 worktree `C:\development\pmart-project\wt-rag-p1`(브랜치 rag/p1-exit-metrics). 커밋은 worktree 에서 하고 `git push origin HEAD:main`, 배포 폴더는 `git pull --ff-only`(같은 파일이 배포 폴더에 수정돼 있으면 내용이 같은지 확인한 뒤 되돌리고 pull).
- 다른 계정의 새 세션은 이전 세션 메모리가 안 보일 수 있다 — **이 문서를 기준으로** 한다.

## 1. 지금 상태 (2026-11-29 15:24)
| 항목 | 상태 |
|---|---|
| main | `34a195dc7`(그 뒤 이 문서 커밋) |
| PMart LAN | **켜짐**. 기동 직후 101개, unhealthy·재시작 없음. 이후 pc2 앱 20개 재배포(20개 health UP) |
| 감시 `PMart LAN Watch` | 켜짐(Ready) |
| Vault(pc2) | **unsealed**. 재시작해도 구글 드라이브 **파일 링크**에서 키를 받아 자동 unseal(실제 드라이브로 14:18 확인) |
| config-server(pc4) | Git + Vault 복합(AppRole `config-server`, 읽기 전용). **서비스는 Vault 를 직접 읽지 않는다**(ADR-0101 ④ 완료) |
| Vault 운영 폴더 | pc2·PC 1 `C:\development\pmart-project\pmart-vault-ops` — `c282a836e`(Vault 파일은 그 뒤 바뀌지 않음) |
| 스냅샷 | `pmart-vault-backups\pmart-vault-20261129-151337.snap`(pc2·PC 1 같음, 내부 체크섬 OK, **복원 시험 안 함**) |

## 2. 오늘 오후에 정해진 것 (사용자)
- **PC 1 의 배포·Vault 작업은 루트 토큰**(ADR-0102). 파일 `deploy/lan/.secrets/vault-root-token`, `render.sh`·`cs_vault_test.sh` 가 읽는다. **폐기하지 않는다.** config-server 는 AppRole 그대로.
- 옛 `pmart-admin`·`pmart-deployer` 토큰은 **폐기하지 않는다.** 32일 주기(11-28 발급)라 `renew` 안 하면 12월 말에 만료. `vault-deployer-token` 파일은 원래 값 그대로(평소에 안 씀).
- **Vault-only 로 바꾸지 않고 Git + Vault 유지**(ADR-0101 — 53개 앱 대조 같음, audit-service 기동 시험 뒤 결정).
- 자동 unseal 링크 파일 사본을 PC 1 `C:\development\pmart-project\.pmart-vault\` 에도 둔다. **폴더 링크는 안 된다**(이번 실패 원인).
- PC 6(네이티브)는 Vault 를 **Eum 방식**으로. PC 6 의 `D:\pmart-keys` 폴더 권한은 "냅둬".

## 3. 한 일 (자세히는 일지 `docs/worklog/platform/2026-11-29.md`)
- 자동 unseal 성공, `vault-remote.sh generate-root`(+`generate_root.py`) 신설·루트 토큰 발급, `unseal-url-save` 폴더 링크 거절.
- `lan-power.sh start` 첫 실제 실행 — zipkin 순서 고침(`docs/operations/2026-11-29-lan-start-zipkin-order-incident.md`).
- 세션 실수: 확인 없이 token 마운트 상한을 10년으로 늘리고 10년 배포 토큰 발급 → 사용자 지적 → 폐기·768시간 원복.
- PC 6 키 묶음 `C:\development\pmart-project\pmart-key-pc6-ver2`(저장소 밖) 중 없던 것(RAG 4개, debug.keystore, `appconfig-bundle` 평문 106개)을 `D:\pmart-keys\` 로 scp(해시 확인). `deploy/lan/README.md` 의 "LAN 전용 비밀은 옮기지 않는다"의 **예외**(사용자 지시, README 문구는 안 고침).
- 명령 모음: `docs/vault/2026-11-29-vault-commands.md`.

## 4. 남은 일
1. ADR-0101 ⑤ — pmart-config `{cipher}`·`signing.keys` 목록·서비스 시험 사본 삭제, config-server `encrypt.key`·salt 제거. **며칠 써 본 뒤, 사용자 지시 때.**
2. `svc-*` AppRole 54개(이제 아무도 안 씀)와 시험용 `appconfig/` 마운트·AppRole `config-server-vault` 정리(`PC2 vault` 세션이 맡기로 했던 일).
3. 파일 정리(**지우기 전에 대상을 보여 주고 확인**): PC 1 `C:\Users\ds\Downloads\` 의 `admin-token.txt`·`deployer-token.txt`·`init-20261128-190106.json`, pc2 평문 묶음 `C:\Users\jong9\pmart-appconfig`(남았는지 미확인), pc2 옛 Vault 사본 `…\pmart-backend\deploy\vault`(TLS 개인키), 옛 PC 6 묶음 `pmart-keys-pc6`·zip. PC 1 `deploy/lan/.secrets/appconfig-bundle` 은 **사용자가 남기라고 함**.
4. 업무 동작 점검 — 오늘 확인은 컨테이너·health 까지다(결제·검색·로그인 등은 안 봄). 루트 토큰으로 한 배포는 pc2 한 번.
5. 그 밖: pc2 개발 폴더 브랜치 `backoffice/customer-list-segments` 의 push 안 한 병합 커밋 1dacfb881·멈춘 옛 컨테이너 정리 결정, pc2 디스크 정리 잔여(잠겼던 TEMP·Gradle — 이번 세션은 확인 안 함), watch.sh 개선(의도적 정지 표시·로그 날짜), `lan-power.sh --with-vault` 여부, 새 RAG 남은 것(실제 push 로 웹훅 확인, chunking→embedding 알림 범위, 미확정 질문 6개, 답변 불가 기준, 8514~8517 인증 없음).

## 5. 커밋 안 된 것 (건드리지 않음)
- 배포 폴더의 결제 모니터링(`services/payment-service/**`, `deploy/lan/monitoring/**`, **미시험**), `docs/rag/planning/2026-11-28-es-first-plan-supplement.md`(사용자가 가져감), `.claude/worktrees/`.

## 6. 다른 세션
| 세션 | 역할·상태(15:24) |
|---|---|
| PC6 네이티브 | 새 계정 세션(Remote Control). **백엔드 main·pmart-config 가 바뀌면 매번 알리고 "다시 빌드하지 말라"** 고 한다. 마지막 알림: 34a195dc7 |
| PC2 vault | Remote Control, idle. `svc-*` 정리 담당이었음 |
| PR 처리용 (백엔드) | PR 검토·병합·배포 |
| PC 확인용 | PC 재시작 준비. **재시작 지시는 사용자만** |
| PC2 프론트 | 프론트 |

## 7. 지킬 규칙 (사용자 지시)
- **방향·질문에는 먼저 대답·계획만**, 도구 작업은 "해줘·진행해·푸시해줘" 뒤에.
- **값을 스스로 정해 설정을 바꾸지 않는다**(기간·상한 등). 목록 순서를 승인받았어도 남은 선택지는 따로 확인한다(10년 토큰 사건).
- **push 는 지시가 있을 때만.**
- 토큰·키·링크는 **사용자가 PC 1 별도 터미널에서**(`!` 금지). 세션이 저장된 링크·루트 토큰 파일을 쓰는 것은 사용자가 시켰을 때 — 값은 화면·로그·문서·메시지·Git 에 남기지 않는다.
- LAN 멈추기·켜기는 `deploy/lan/lan-power.sh`(의존 순서). "꺼"는 stop 만(`down` 금지). Vault 는 묻지 않으면 멈추지 않는다.
- 서브에이전트(Agent·Workflow·fork) 쓰지 않는다. 무거운 시험 전 실메모리 4GB 확인. 답·글은 한국어.
- 파일 쓰기가 성공했는지 확인한 뒤에만 시험. 백슬래시가 든 내용은 Python·sed 대신 Edit 도구.
- Docker 정리: `container prune`·`system prune -a --volumes`·`volume prune -a` 금지, `pmart-vault_*`·`pmart-lan_*` 볼륨 지우지 않음.

## 8. 읽을 문서
- Vault 운영 정본 `docs/vault/vault-server.md`, 결정 ADR-0100·0101·0102
- 장애: `docs/operations/2026-11-28-vault-all-rollout-incident.md`, `2026-11-29-lan-stop-watch-restart-incident.md`, `2026-11-29-lan-start-zipkin-order-incident.md`
