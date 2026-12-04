<div align="center">

<sub><a href="https://github.com/code-and-pick">PMart</a> · 서버</sub>

# ⚙️ PMart Backend

**동네 MFC 에서 바로 꺼내 배달하는 퀵 커머스 — 그 뒤에서 도는 서버 전부**

<a href="https://github.com/code-and-pick"><img src="https://img.shields.io/badge/PMart_%EC%86%8C%EA%B0%9C-7C5CFF?style=for-the-badge&logo=github&logoColor=white" alt="PMart 소개"></a> <a href="https://github.com/code-and-pick/pmart-clients"><img src="https://img.shields.io/badge/%EC%95%B1%C2%B7%EC%9B%B9-2B3150?style=for-the-badge&logo=flutter&logoColor=white" alt="앱·웹"></a> <a href="https://github.com/code-and-pick/pmart-config"><img src="https://img.shields.io/badge/%EC%84%A4%EC%A0%95-2B3150?style=for-the-badge&logo=spring&logoColor=white" alt="설정"></a>

<img src="docs/images/readme/tech-stack.png" width="820" alt="아키텍처 — 기술 스택">

<br>

<img src="docs/images/readme/order-flow.webp" width="820" alt="고객 주문, MFC PDA 피킹, 라이더 픽업, 고객 앱 실시간 위치">

<sub>↑ 이 화면들은 모두 이 저장소의 서버를 상대로 찍었습니다</sub>

</div>

<br>

> 주문 한 건이 고객 앱 → MFC → 라이더를 거쳐 집 앞까지 가는 동안 필요한 **모든 서버**가 이 저장소에 있습니다.

<sub>📖 <b>MFC</b> 동네 소형 물류센터 &nbsp;·&nbsp; <b>DC/CDC</b> 중앙 물류센터 &nbsp;·&nbsp; <b>사가</b> 여러 서비스에 걸친 작업을 순서대로 잇고, 실패하면 되돌리는 방식</sub>

<table>
<tr>
<td align="center" width="200">

### 🛒 주문 · 결제
<sub>상품 · 검색 · 장바구니<br>주문 사가 · 토스페이먼츠</sub>

</td>
<td align="center" width="200">

### 📦 MFC 이행
<sub>재고 예약 · 작업 배정<br>피킹 · 포장 · 인계</sub>

</td>
<td align="center" width="200">

### 🛵 배송
<sub>배차(OR-Tools) · 라이더<br>위치 추적 · 배달 완료</sub>

</td>
<td align="center" width="200">

### 🚚 재고 보충
<sub>DC 출고 · 간선 운송<br>MFC 입고 · 재고 원장</sub>

</td>
</tr>
</table>

## 📊 한눈에

| 🧩 업무 서비스 | 🚪 플랫폼 앱 | 📚 공통 라이브러리 | 📜 API 규격 | 📨 이벤트 종류 | 📝 결정 기록 |
|:---:|:---:|:---:|:---:|:---:|:---:|
| **50** | **4** | **6** | **61** | **231** | **106** |

> [!NOTE]
> 2026-10-23 첫 커밋, 다음 주부터 사무실 PC 5대(LAN)에 나눠 올려 **지금도 실제로 돌고 있습니다.** 앱 · PDA · 시뮬레이터가 이 서버에 붙어 씁니다.

## 🚚 DC → MFC 재고 이동

<div align="center">

MFC 보충 요청을 DC 가 **Wave** 로 묶어 피킹 · 상차 → 간선 운송 → MFC 가 하차 · 검수 · 적치 → 재고 원장 반영

<br>

<img src="docs/images/readme/transfer.webp" width="760" alt="DC Wave 피킹·상차부터 MFC 입고·재고 반영까지">

</div>

## 🗂️ 서비스 영역

**MSA(마이크로서비스 아키텍처)** 로 만들었습니다. 서버를 하는 일에 따라 **업무 서비스 50개**로 나누고, 서비스마다 자기 데이터베이스를 따로 둡니다. 서로의 데이터는 API 나 이벤트로만 주고받습니다.

| 영역 | 맡은 일 |
|---|---|
| 🛍️ **커머스** | 상품 · 검색 · 장바구니 · 가격 · 쿠폰 · 리뷰 |
| 💳 **주문 · 결제** | 주문 접수와 진행, 취소 · 반품, 토스페이먼츠 결제 |
| 📦 **MFC** | 동네 센터의 재고 · 피킹 · 포장 · 입고 |
| 🏭 **DC** | 중앙 물류센터의 재고 · 입고 · 출고 |
| 🚚 **간선 운송** | DC → MFC 트럭 계획과 운행 기록 |
| 🛵 **배송** | 배달 가능 지역 · 배차 · 라이더 · 위치 추적 |
| 🔐 **플랫폼** | 로그인(고객 · 라이더 · 직원) · 인사 · 승인 · 알림 · AI 상담 · 설정 |

<sub>서비스별 경계는 [`docs/architecture/service-map.md`](docs/architecture/service-map.md) 에 자세히 있습니다.</sub>

## 🧩 구조

```mermaid
flowchart LR
    subgraph Client[앱 · 웹]
        CA[고객 앱]
        RA[라이더 앱]
        MA[MFC 앱]
        BO[백오피스 웹 5종]
    end
    Client --> GW[api-gateway<br/>토큰 확인 · 처리율 제한]
    GW --> SVC[업무 서비스 50개<br/>서비스마다 자기 DB]
    SVC -->|같은 트랜잭션| OB[(outbox)]
    OB --> DBZ[Debezium] --> K{{Kafka 3노드}}
    K --> SVC
    K -.재시도 소진.-> DLT[(DLT · dead_letter)]
    K --> LS[Logstash] --> ES[(Elasticsearch<br/>상품 검색)]
    CFG[config-server] -.설정.-> SVC
    EU[eureka] -.위치.-> GW
```

1. 앱과 웹은 모두 **API 게이트웨이** 한 곳으로 들어옵니다. 여기서 로그인 토큰을 확인합니다.
2. 게이트웨이가 요청을 맞는 서비스로 보냅니다.
3. 서비스가 일을 끝내면 **"무슨 일이 있었는지"를 이벤트로 남기고**, Kafka 가 그 소식을 필요한 서비스에 전합니다.

## 💡 이렇게 만들었습니다

<table>
<tr>
<td width="50%" valign="top">

#### 🔁 주문이 중간에 실패해도 꼬이지 않게
결제 · 재고 · 배송처럼 여러 서비스를 거치는 일은 **순서를 정해 하나씩** 진행하고, 중간에 실패하면 **이미 한 일만 되돌립니다**(사가 패턴).

</td>
<td width="50%" valign="top">

#### 📨 이벤트를 잃어버리지 않게
데이터 저장과 이벤트 기록을 **한 번에 같이** 하고(Outbox), 따로 읽어서 Kafka 로 보냅니다. 받는 쪽은 같은 이벤트가 두 번 와도 **한 번만 반영**합니다.

</td>
</tr>
<tr>
<td valign="top">

#### 📜 API 규격이 먼저
API 를 바꿀 때는 **규격 문서(OpenAPI)부터** 고치고, 서버 · 앱 코드는 그 문서에서 자동으로 만듭니다. 서로 말이 안 맞을 일이 없습니다.

</td>
<td valign="top">

#### 🧮 배차 · 작업 배정은 최적화로
어느 라이더에게 맡길지, MFC 작업자에게 어떤 순서로 일을 줄지는 **Google OR-Tools** 로 계산합니다.

</td>
</tr>
<tr>
<td valign="top">

#### 🔍 사람처럼 알아듣는 검색
초성 · 띄어쓰기 · 오타를 고쳐 찾고, **뜻으로도 찾습니다** — "빨간 라면" 을 치면 신라면이 나옵니다.

</td>
<td valign="top">

#### 🤖 AI 상담
운영자 · 고객 상담에 **사내 문서를 찾아 답하는 AI(RAG)** 를 씁니다. 모델은 외부가 아니라 **로컬(Ollama)** 에서 돌립니다.

</td>
</tr>
<tr>
<td valign="top">

#### 🔐 사용자마다 다른 로그인
고객(Google · 카카오 · 네이버), 라이더, 직원(Keycloak SSO) 로그인을 따로 두고, 게이트웨이가 **누가 어디까지 들어올 수 있는지** 확인합니다.

</td>
<td valign="top">

#### 📈 지켜보기
로그는 Elastic Stack, 지표는 Prometheus · Grafana, 요청 흐름은 Zipkin 으로 봅니다.

</td>
</tr>
</table>

<sub>결정마다 이유를 기록해 두었습니다 — [`docs/adr/`](docs/adr/) (결정 기록 106개)</sub>

## 📈 얼마나 버티나 — 부하 시험

2026-11-27, 사무실 서버에 **비회원 고객**이 상품을 둘러보고 · 검색하고 · 장바구니에 담는 부하를 JMeter 로 걸었습니다.

| 동시 사용자 | 초당 처리 | 오류 | 응답 시간 (95%) |
|---:|---:|---:|---:|
| 100명 | 44.6건 | 0% | 54ms |
| 200명 | 88.8건 | 0% | 59ms |
| 300명 | 132.7건 | 0% | 72ms |

- ✅ **300명까지 오류 없이** 0.1초 안에 응답했습니다.
- ⚠️ 같은 300명이 쉬지 않고 몰아치면(초당 260건 근처) 장바구니 · 상세가 느려졌습니다. CPU 가 아니라 **서비스당 DB 연결 수(5개)** 가 먼저 찼습니다.
- 🧾 부하 중에 넣은 주문도 결제부터 주문 확정까지 **약 1.1초** — 평소와 같았습니다.

<sub>자세한 결과: [`docs/operations/2026-11-27-jmeter-load-test-result.md`](docs/operations/2026-11-27-jmeter-load-test-result.md)</sub>

## 🚀 시작하기

JDK 21 과 Docker 가 필요합니다. (Windows 는 `./gradlew` 대신 `.\gradlew.bat`)

```bash
./gradlew build                            # 전체 빌드
./gradlew :services:<이름>:test            # 서비스 하나 테스트
./gradlew :services:<이름>:check           # 단위 + 통합 + 규격 검사
./gradlew check -PskipIntegration=true     # Docker 없이 검사
```

서비스를 띄울 때는 **설정 서버를 먼저** 올립니다.

```bash
./gradlew :platform-services:config-server:bootRun --args='--spring.profiles.active=local'
./gradlew :services:<이름>:bootRun --args='--spring.profiles.active=local'
```

## 📂 폴더 구성

```
services/            업무 서비스 50개 (각자 독립된 Spring Boot 앱)
platform-services/   게이트웨이 · 설정 서버 · 서비스 목록(Eureka)
libraries/           여러 서비스가 함께 쓰는 코드 (보안 · 메시징 · 로그 등)
contracts/           API 규격(OpenAPI)과 이벤트 규격
deploy/              로컬 · 사무실(LAN) 배포 스크립트
docs/                업무 정책 · 설계 · 결정 기록 · 작업 일지
```

## 📑 설계 · 개발 기록

| 문서 | 볼 수 있는 것 |
|---|---|
| [업무 정책](docs/business/overview.md) | 주문부터 배송까지 팀이 확정한 업무 규칙 |
| [서비스 지도](docs/architecture/service-map.md) | 50개 서비스가 각자 맡는 일과 경계 |
| [아키텍처 설계](docs/architecture/architecture-design.md) | 서비스 간 통신 · 사가 · 단계별 구축 계획 |
| [결정 기록(ADR)](docs/adr/) | 기술을 고를 때마다 남긴 이유와 대안 |
| [작업 일지](docs/worklog/) | 날마다 무엇을 만들고 어떻게 검증했는지 |

## 👥 팀

<table>
<tr><th width="80">이름</th><th width="240">비즈니스 로직</th><th>개발</th></tr>
<tr><td align="center">배희지</td><td>Commerce</td><td>플랫폼(로그인·인증, 인사, 승인, API 게이트웨이, 공통 라이브러리, LAN 배포), 커머스·주문·결제·검색 서비스</td></tr>
<tr><td align="center">오화실</td><td>SCM</td><td>AI 상담(RAG)</td></tr>
<tr><td align="center">윤서영</td><td>Delivery, TMS, MFC·DC 규모</td><td>라스트마일 배송·라이더 서비스, CDC(중앙 물류센터) 서비스</td></tr>
<tr><td align="center">이유현</td><td>MFC</td><td>MFC 서비스</td></tr>
<tr><td align="center">이종근</td><td>WMS</td><td>백오피스 서버(backoffice-bff)·상담/사건 서비스</td></tr>
<tr><td align="center">전소영</td><td>OMS</td><td>AI 상담(RAG)</td></tr>
</table>

앱·웹 담당까지 넣은 전체 팀 구성은 [code-and-pick](https://github.com/code-and-pick#팀) 에 있습니다.

---

<div align="center">

<sub>지도: 서성원 훈련 교사</sub>

</div>
