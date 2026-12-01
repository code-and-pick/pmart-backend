# 지시서 1011 §7 — 고객 전체 주문 목록을 ES 조회로 (2026-12-01, 진행 중)

## 1. 지금 계약(고정) — order-service `GET /orders`(listOrders, 0.27.x)

| 항목 | 지금 계약 | ES order-search 에 있나 |
|---|---|---|
| 누가 | 고객 토큰만(그 밖 403), 본인 확정 주문만, 숨긴 주문 제외 | access.customerId·visibility 있음 |
| 정렬 | confirmedAt 내림차순 | confirmedAt 있음 — 같은 시각은 orderId 로 안정 정렬 필요 |
| 쪽 | size(PageSize)·cursor(불투명, 다음 쪽도 같은 status·from·to·q) | 새로 — 고객·조건에 묶인 커서 |
| status | OrderStatus 하나 | status 있음 |
| from·to | Asia/Seoul 달력 날짜(확정 시각, 둘 다 포함). **둘 다 없으면 최근 3개월**(오늘 3개월 전 0시부터). 하나만 주면 그쪽만, from>to 400 | confirmedAt range |
| q | 어느 주문행이든 주문 당시 상품명 사본 부분 일치(대소문자 무시, 공백 정리, 100자) | lines.productName(nested) — 부분 일치 방식 확인 필요 |
| orderNumber·orderId·status·deliveryMode·totalAmount | 있음 | 있음 |
| orderedAt | = confirmedAt | 있음 |
| itemCount | 주문행 수량 합 | lines.qty 합으로 계산 |
| representativeItem | 첫 주문행 productId·sku·productName·optionLabel·quantity | **productId·optionLabel 없음** |
| lines(최대 5) | orderLineId·productId·sku·productName·optionLabel·imageUrl·quantity·lineAmount·paidQuantity·freeQuantity | **productId·optionLabel·freeQuantity 없음**, lineAmount = unitPrice×qty 계산, imageUrl 은 상품 사본(products.imageUrl)으로 |
| mfcName | 센터 이름(center-master, 고객 공개) | **없음** |

## 2. 빠진 것을 채우는 길(원천 → 사건 → 색인)

1. order-service: OrderConfirmed 사건 lines 와 내부 내보내기(`/internal/order-search-exports`) 줄에 productId·optionLabel·freeQuantity(선택 칸, 원장 customer_order_line 에 이미 있음).
2. search-service 주문 적재: 줄에 세 칸 저장, 센터 이름 mfcName 을 적재 때 center-master 로(상품 콘텐츠를 적재 때 보강하는 것과 같은 방식, 조회마다 부르지 않음). 매핑 추가.
3. 과거 주문: 기존 주문 백필(OrderBackfill)을 다시 돌려 채운다(멱등·최신 버전 보호 그대로).
4. hybrid-query: 같은 계약의 목록 조회(본인 범위 = 토큰, 커서는 고객·조건 해시에 묶음, confirmedAt+orderId 정렬, 색인 시각 asOf).
5. 게이트웨이: **GET `/api/v1/orders` 하나만** hybrid-query 로(POST·`/orders/{id}`·하위 명령은 order-service 그대로). 전환 전 그림자 비교(같은 고객·조건에서 order-service ↔ hybrid 목록 비교) 후 사용자 확인.
6. 앱: 계약을 그대로 두므로 고치지 않는다. 채팅 최근 주문 선택(기본 5·최대 10·앱 48시간)은 따로 — 넓히지 않는다.

## 3. 진행 기록
| 단계 | 상태 | 시험 |
|---|---|---|
| 1 order-service 사건·내보내기 칸(0.28.0) | 구현 | order-service 단위 64·통합 44 |
| 2 search-service 주문 사본 칸·매핑 | 구현 | search-service 단위 63·통합 28 |
| 3 과거 주문 백필 | **끝** — BF-a259f5c1 DONE 1쪽·99건·쓴 99(같은 버전이라도 비어 있는 주문 당시 사본 칸만 채움, 6f481c9f3). 뒤 확인: 99건 모두 mfcName·줄 productId·freeQuantity 있음 | search 단위 64 |
| 4 hybrid-query GET /orders(0.14.0) | 구현 | OrderListRulesTest 3, OrderQuestionIT customerFullOrderListFromCopy(본인·숨김 제외·쪽 넘김·남의 커서 400·조건 바뀐 커서 400·상태·부분 일치·기간·빈 목록·직원 403), 단위 58·통합 24 |
| 5 게이트웨이 GET /api/v1/orders 만 | 준비(설정 미적용) — 그림자 비교·사용자 확인 뒤 | api-gateway 41 |
| 6 앱 | 바꾸지 않음(같은 계약) | — |

게이트웨이 경로(준비안):
```yaml
- id: hybrid-query-order-list # 지시서 1011 §7 — 고객 주문 목록 조회만(정확한 경로 + GET). 생성·상세·취소는 아래 order-service 그대로
  uri: ${pmart.gateway.upstream.hybrid-query-service}
  predicates:
    - Path=/api/v1/orders
    - Method=GET
  order: -100
```

## 4. 그림자 비교(2026-12-01 14:15 KST, 사용자 "그 비교 계정에서 비교해줘")

목포 MFC 시험 고객(lan-test-accounts.md — 조회만, 주문 만들지 않음). 옛 = 게이트웨이 GET /api/v1/orders(지금 order-service), 새 = hybrid-query :8517 GET /api/v1/orders. 모든 쪽을 끝까지 넘겨 주문 ID 순서와 칸(orderId·orderNumber·status·orderedAt·totalAmount·itemCount·deliveryMode·mfcName·representativeItem·줄 11칸 — imageUrl 포함)을 비교.

| 조건 | 쪽 크기 | 옛 건수 | 새 건수 | 쪽 수(옛/새) | 순서 같음 | 불일치 칸 |
|---|---|---|---|---|---|---|
| 기본(최근 3개월) | 50 | 6 | 6 | 1/1 | 예 | 0 |
| 기본 | 3 | 6 | 6 | 2/2 | 예 | 0 |
| status=COMPLETED | 50 | 6 | 6 | 1/1 | 예 | 0 |
| status=CANCELLED | 50 | 0 | 0 | 1/1 | 예 | 0 |
| q=우유 | 50 | 1 | 1 | 1/1 | 예 | 0 |
| 11-01~11-30 | 50 | 6 | 6 | 1/1 | 예 | 0 |
| from=09-01 | 7 | 6 | 6 | 1/1 | 예 | 0 |

한계: 이 고객 주문은 6건(모두 COMPLETED) — 취소·부분 취소·반품 상태, 쪽 경계 여러 번은 통합 시험으로만 확인. 막 주문한 건은 색인 지연(보통 수 초)만큼 늦게 나온다.
