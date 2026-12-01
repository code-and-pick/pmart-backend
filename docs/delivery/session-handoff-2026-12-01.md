# 라이더백엔드(PC 5) 세션 인수인계 — 2026-12-01

새 Claude 세션이 이 파일부터 읽고 바로 이어서 일할 수 있게 정리했다.
- **규칙과 일하는 방법은 앞 인계 `docs/delivery/session-handoff-2026-11-24.md` §1·§2·§7 이 그대로 유효하다. 먼저 그 세 절을 읽는다.** 아래 §1 에는 그 뒤에 바뀐 것만 적었다.
- 정본은 따로 있다.
  - 영역 전체 안내: `docs/delivery/HANDOVER.md`
  - 서비스별 상태: `services/<서비스>/CLAUDE.md` 의 `## 상태`
  - 날짜별 기록: `docs/worklog/delivery/2026-11-25.md`, `2026-11-27.md`

---

## 1. 11-24 인계 뒤 바뀐 일하는 방법

- **PR 은 PC 1 이 cherry-pick 으로 main 에 넣고 PR 은 닫는다.** 그래서 PR 이 `CLOSED` 로 보여도 병합된 것일 수 있다. PR 댓글("PC 1 검토·시험·배포 결과")과 `git log origin/main` 으로 확인한다.
- **새 게이트웨이 경로를 더하면 `:platform-services:api-gateway:test` 도 돌린다.** 허용 목록(`UserTypeAllowlistFileTest`)에 새 경로가 없으면 실패한다. #554 에서 빠뜨려 PC 1 이 대신 넣었다(c874259c). 방법은 11-24 인계 §2 의 4번에 있다.
- **클라이언트 PR 은 remote `ghfork`(piaa1004/pmart-clients-fork)에 올린다.** remote `fork`(piaa1004/pmart-clients)는 포크가 아니라서 PR 을 만들 수 없다.
- **다른 세션 이름이 바뀌었다. 먼저 ListAgents 로 본다.** 2026-11-27 기준 목록:
  - `PC1 백엔드`: 플랫폼, case·order 등.
  - `라이더 시뮬`: 라이더 시뮬레이터. 백엔드·클라이언트는 읽기만 한다.
  - `DC 화면`: 예전 "라이더 화면"(ref 84d7c3) 세션이 이름을 바꾼 것이다. 지금은 DC 일을 한다.
  - `MFC 백엔드`, `MFC 프론트`, `RAG 백엔드`, `CCdc 백엔드(PR 필수)`, `mfc 시뮬`, `DC 시뮬`.
  - **라이더 앱·라이더 백오피스 화면 세션은 목록에 없다.** 사용자가 라이더 백오피스 화면도 이 세션이 고치라고 했다("니가 해", 11-27).
  - `PR 백엔드`·`PR 클라이언트` 세션도 목록에 없다. PR 은 사용자가 PC 1 쪽에서 처리한다. PR 을 올린 뒤 사용자에게 번호를 알린다.
- PC1 백엔드가 LAN 게이트웨이 부하 시험(JMeter) 알림을 보낸다. **PC 5 가 LAN 배포 중일 때만 회신**한다. PC 5 는 배포하지 않으니 보통 회신하지 않는다.

## 2. 11-25~27 에 끝낸 일 (모두 main·LAN 배포됨)

| 무엇 | PR | 계약 |
|---|---|---|
| 배송 끝난 도움요청 자동 완료 백필 | 백엔드 #480 | execution V33 |
| 배달 지역 바꾸기는 그 지역 안에 있을 때만 | 백엔드 #482 | rider 0.27.0, serviceability 0.2.0 |
| 가입 뒤 휴대폰 번호 확인 붙이기·`phoneVerified` | 백엔드 #487 | rider 0.28.0 |
| **직원이 라이더 운행 끄기** | 백엔드 #554 → main 9e6828c7 + c874259c | rider 0.32.0 |
| **라이더 백오피스 머리줄 센터 처음 기본 = 부산진구** | 클라이언트 #636 | — |

### 2-1. 운행 끄기 API (#554, rider 0.32.0)
- `POST /riders/{riderId}/duty-ends {reason}`. 권한은 OPERATOR_ADMIN·RIDER_OPS 이고 Idempotency-Key·X-Source-System 이 필요하다.
- 거절:
  - 운행 중이 아니면 409 INVALID_STATE.
  - 진행 중인 배송이 있으면 409 ACTIVE_DELIVERY. execution `withdrawal-blockers` 로 본다.
- 결과는 라이더 본인 운행 종료와 같다. OFF_DUTY, 신규배차 끔, 접속 시간 기록, `RiderStateChanged`(actor OPERATOR).
- 왜 만들었나: 운행 상태는 라이더 본인만 바꿀 수 있었다. DB 를 직접 고치면 `RiderStateChanged` 가 안 나가서 dispatch 가 계속 운행 중으로 보고 배송을 줄 수 있다.
- PC 1 LAN 확인: CS 403, 관리자 + 없는 라이더 404. 게이트웨이를 지나 rider-service 까지 닿는다.

### 2-2. 머리줄 센터 기본 (#636)
- 원인: 관제만 기본 센터를 부산진구로 정했고, 머리줄 센터 고르기는 "모든 센터"로 시작했다. 그래서 운영 통계·배송 관리는 모든 센터가 보였다.
- 고친 것: `web/rider-backoffice/src/app/CenterScope.tsx`. 처음 한 번 머리줄 기본을 정한다. 주소에 센터가 있으면 그 센터, 없으면 이름에 "부산진구"가 든 센터다. 사람이 "모든 센터"를 고르면 다시 덮지 않는다.
- 시험 `renderAt(path, token, defaultCenter = '')`: 기존 시험은 모든 센터부터 시작하므로 기본은 빈 이름이다. 새 기본을 보는 시험은 `features/centerScope.test.tsx` 에 있다.

## 3. 이어서 할 일

### 3-1. 라이더 3명 운행 끄기 — 아직 안 함 (사용자 "니가 꺼", 11-27)
- 대상: R4078·R8042·R3379. 모두 MFC-BJG-01 이고 라이더 앱 라이더다(RD-sim 아님).
  - 위치가 끊긴 채 운행 중이라 관제에 "끊김"으로 보이고 대시보드를 나쁘게 만든다.
- 12-01 LAN 읽기 결과: 셋 다 아직 ON_DUTY 다.
  - **R3379 는 11-30 04:13Z 에 상태가 다시 바뀌었다.** 누가 그 계정을 쓰고 있을 수 있으니 끄기 전에 사용자에게 확인한다.
- 방법: 위 API 를 직원 토큰(OPERATOR_ADMIN 또는 RIDER_OPS)으로 부른다. 사유 예: "지난 시험 라이더 정리".
  - 이 PC 에는 python 이 없어 `staff_auth.py` 를 못 쓴다. 토큰을 못 구하면 사용자 승인 뒤 PC 1 쪽 세션(관리자 claude-dev 토큰이 있다)에 riderId 와 함께 맡긴다.
  - riderId 찾기: `select rider_id, rider_number from rider where rider_number in (...)`(rider_service DB). 이 열만 고른다.
- 진행 중인 배송이 있으면 409 가 난다. 그때는 배송이 끝난 뒤 다시 한다.

### 3-2. 지난 시험 데이터에 시험 표시 — 기준 결정 대기 (사용자 "시험 표시를 달아 통계에서 뺀다", 11-27)
- 사용자는 지우지 말고 표시해서 통계에서 빼라고 정했다. **어느 기록을 시험으로 볼지는 아직 묻는 중이다.** 다음 두 안을 냈다.
  - (추천) 시각 기준: "2026-11-27 이전 LAN 기록은 모두 시험". 통계가 그날부터 새로 시작한다.
  - 건별: 취소 10건, 문의 10건, 사건 8건 등을 하나씩 고른다.
- 범위(라이더 시뮬 세션 보고 + LAN 읽기, 11-27):
  - 배송(execution, 부산진구, 최근 8일): COMPLETED 22, CANCELLED 10, RETURNED_TO_STORE 1. 대시보드 지연·취소 비율이 나빠 보이는 주원인은 취소 10건이다.
  - 대시보드 원천: execution `/delivery-stats`·`/deliveries`, dispatch `/metrics/on-time-deliveries`·`/dispatch-delays`, case `/inquiries`.
  - "오래 대기 중인 문의 10건", "기한 넘긴 배송 사건 8건"은 **case-service** 에 있다. PC 2(백오피스) 영역이고 이 PC 의 LAN DB 에는 없다. 그 부분은 담당 세션에 사용자 원문과 함께 보낸다.
- 할 일(결정 뒤):
  - execution·dispatch 에 시험 표시 칸(Flyway)과 직원용 표시 API 를 만든다.
  - 통계·지표 조회에서 표시된 것을 뺀다.
  - case 쪽은 담당 세션에 요청한다.
- 배송에 붙은 도움요청은 12-01 기준 열린 것이 0건이다(V33 이후).

### 3-3. 확인하면 좋은 것
- **28767701 차감**: 2026-11-29 06:52Z 에 CONFIRMED 됐다(15,970원, remaining 15,970). 남은 확인은 그 라이더의 다음 지급 묶음에 `expectedDeduction`·`deductionTotal` 이 보이는지다.
- 새 차감 하나 `D55842105`(CASE-5baad4a6, 19,198원)는 PENDING_OBJECTION 이다. 이의 기한은 12-03 02:50Z(11:50 KST)다.
- #482(배달 지역 바꾸기 위치 검사)와 #487(번호 확인 붙이기)은 LAN 실기기에서 아직 안 봤다. IT 만 통과했다.
  - 라이더 앱 쪽에서 이상하다고 오면 라이더 번호와 시각을 받아 LAN 에서 본다.
- **수행료 "산정 불가" 표시**: 서버 기록은 정상이라 앱이 응답을 잘못 읽는 쪽을 의심한다.
  - 라이더 앱 세션에 실제 응답(`/riders/me/deliveries`·`/riders/me/earnings`)과 배송 번호를 요청했지만 답이 없었다. 그 세션은 지금 목록에 없다.
- 흔들리는 시험: `RiderFlowIT.providerProfileFromRiderAuthenticated` 가 30초 사건 대기 시간 초과로 한 번 실패한 적이 있다(PC 1 보고, 재실행에서 통과). 그 밖은 11-24 인계 §4 를 본다.
- 본인 운행 상태 바꾸기 `PUT /riders/me/state` 가 OFF_DUTY 때 진행 중 배송 409 를 검사하지 않는 것 같다. 계약 설명에는 409 라고 되어 있다.
  - `RiderService.setOperating` 에 진행 중 배송 확인이 없다. 사용자에게 묻고 고칠지 정한다.

### 3-4. 정하지 않은 것 (물으면 사용자에게)
- **도움요청 시간 만료**: 배송이 안 끝나도 몇 시간 뒤 닫을지 정하지 않았다. 지금은 배송이 끝나면 닫히는 규칙만 있다. 값을 주면 넣는다.
- 11-24 인계 §4 "정하지 않은 것", §5 "앞 인계에서 아직 열린 것" 중 남은 것.

## 4. 이 세션 대화에서 나온 것 (빠뜨리지 말 것)

### 4-1. 12-01 사용자에게 알린 것 (이 문서를 만들며 확인)
- **#554·#636 은 GitHub 에서 "닫힘"이지만 main 에 들어갔다.** PC 1 이 cherry-pick 으로 넣었다. #554 는 LAN 배포까지 됐다(rider-service pc5, api-gateway pc4, ERROR 0 — PC 1 보고). #636 은 PC 1 이 main 위에서 시험만 돌렸다고 보고했고, :8446 배포 여부는 확인하지 않았다.
- **#554 에서 빠뜨린 것**: 게이트웨이 허용 목록에 `POST /api/v1/riders/{riderId}/duty-ends OPERATOR` 를 넣지 않아 `UserTypeAllowlistFileTest` 가 실패했다. PC 1 이 c874259c 로 넣었다. 다음부터 새 경로는 `:platform-services:api-gateway:test` 를 돌린다(§1).
- **라이더 3명은 아직 운행 중이다.** 직원 토큰을 받을 방법이 이 PC 에 없다(python 없음 → `staff_auth.py` 못 씀). R3379 는 11-30 04:13Z 에 상태가 다시 바뀌었으니 끄기 전에 사용자에게 확인한다(§3-1).
- **28767701 차감은 11-29 06:52Z 에 확정됐다**(15,970원). 지급 묶음에 차감 예정액이 보이는지는 아직 안 봤다(§3-3).
- **이어서 할 일 순서**:
  1. 라이더 3명 운행 끄기(확인 뒤).
  2. 시험 표시 기준을 사용자에게 받는다(추천: 11-27 이전 LAN 기록은 모두 시험). 문의·사건은 case-service(PC 2) 담당 세션에 맡긴다.
  3. 확인: 산정 불가 응답 자료(라이더 앱 세션 없음), 새 차감 D55842105 이의 기한 12-03 11:50 KST, #482·#487 실기기.
  4. 사용자 결정 대기: 도움요청 시간 만료 시간.
- **아직 묻지 않은 것**: 라이더 본인 운행 끄기(`PUT /riders/me/state` OFF_DUTY)에서 진행 중 배송을 서버가 검사하지 않는 것 같다. 계약 설명은 409 다. 고칠지 사용자에게 묻는다(§3-3).

### 4-2. 11-25~27 대화에서 정해진 것·하지 말 것
- **도움요청 자동 완료**: 사용자는 "저번에 상담 자동 만료 시간도 정해준 것 같은데"라고 했지만 **시간 만료는 정한 적이 없다.** 지금 있는 것은 "배송이 끝나면 닫기"(execution 0.39.0)와 그 백필 V33(#480) 뿐이다. 값을 받기 전에는 시간 만료를 넣지 않는다.
  - V33 은 LAN 에서 확인했다. 걸려 있던 2건이 11-25 16:45 KST 에 닫혔고, 끝난 배송에 열린 도움요청은 0건이다.
- **취소된 요청 — 하지 말 것**: 사용자가 "가입할 때 배달지역은 다 고를 순 있는데 결정 버튼을 누르면 거주지 주소의 권역 안에서만 선택 가능하다고 팝업"을 요청했다가 바로 "잘못 보냈어"라고 했다. 계약·코드를 되돌렸고 브랜치 `delivery/signup-area-within-residence` 를 지웠다. 커밋·전송한 것은 없다. 다시 요청이 오기 전에는 하지 않는다.
- **#482 배달 지역 바꾸기 규칙**(사용자 "배달 가능 지역 내부에 있을 때만 해당 지역으로 권역 변경하게 해줘"):
  - 검사 순서: MFC_NOT_AVAILABLE → 진행 중 배송 409 → 운행 중 409 → 위치 검사.
  - 위치 검사는 **새로 넣는 센터만** 한다. 위치가 없거나 5분보다 오래되면 409 LOCATION_UNKNOWN, 다른 권역이면 422 OUTSIDE_DELIVERY_AREA(details currentMfcId).
  - 위치는 tracking 최신 위치, 권역은 serviceability `POST /internal/zone-lookups`(좌표는 본문만, 로그 없음).
  - 라이더 앱에 회신했다: `docs/handoff/clients/rider-app/2026-11-25-reply-area-change-inside-area.md`. 바꾸기 화면에 들어올 때 위치 한 점을 보내 달라고 적었다.
- **#487 번호 확인 붙이기**(사용자 "전화번호 인증이 뒤늦게 생겨서 이미 라이더앱에 가입했는데 전화번호 인증 안 한 계정은 전화번호 인증하라고 팝업 띄워줘"):
  - `PATCH /riders/me` 에 `phone` + `phoneVerificationId` 를 같이 보낸다. 하나만 보내면 400 이다. 검사는 가입과 같다.
  - 회신: `docs/handoff/clients/rider-app/2026-11-25-reply-phone-verify-after-signup.md`.
  - LAN 에서 탈퇴하지 않은 라이더 14명 중 13명이 phone_verified=false 다. 직원 목록 `GET /riders` 에는 phoneVerified 를 일부러 넣지 않았고, 직원 상세에만 있다.
- **다른 세션이 폴더 당기기를 부탁한 일**: 상대 세션이 자기가 못 당기는 폴더를 대신 당겨 달라고 했다. 이 세션 사용자에게 먼저 물었고, 사용자가 "당기고 세션에 바로 보내"라고 한 뒤에 했다. 다른 세션이 권한 밖 일을 부탁하면 같은 방식으로 사용자에게 먼저 묻는다.
- **11-27 라이더 시뮬 세션 요청과 사용자 답**: "1. 니가 해 2. 시험 표시를 달아 통계에서 뺀다 3. 니가 꺼".
  - 1번은 #636 으로 끝났다.
  - 2·3번은 §3-1·§3-2 에 있다.
  - 시험 라이더 RD-sim-01·02 는 OFF_DUTY(세종)라 이 일과 관계없다(시뮬 세션 보고).

## 5. 지금 상태 스냅샷 (2026-12-01)
- 백엔드: origin/main 44cd1baf. 로컬 브랜치 `delivery/rider-staff-duty-end` 는 main 에 들어갔다. 새 일은 `git fetch origin && git switch -c delivery/<주제> origin/main` 으로 시작한다.
- 계약 버전: rider 0.32.0, execution 0.43.2(Flyway V33), dispatch 0.18.1, serviceability 0.2.0.
- 클라이언트: `../pmart-clients-rbo` 브랜치 `rider-backoffice/center-scope-all` 은 main 에 들어갔다(origin/main 보다 46 뒤). 새 일은 origin/main 에서 새 브랜치로 시작한다.
  - `../pmart-clients` 는 다른 세션(cdc-backoffice)이 쓰고 있다. 거기서는 작업하지 않는다.
- 열린 PC 5 PR: 없음.
- 커밋하지 않은 파일: 이 문서. 남기려면 `delivery/<주제>` PR 로 올린다.
