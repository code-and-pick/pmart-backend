# 운영 관측 — 41개 데이터 영역 연결 상태 (작업 지시서 v2·v3 단계 A)

- 대상 지시서: [`docs/rag/planning/2026-11-30-es-first-all-data-handoff-v3.md`](../../../planning/2026-11-30-es-first-all-data-handoff-v3.md)(Codex 작성, 원본 그대로 보관 — 관측은 v2 로 했고 v3 는 v2 전체에 단계 D 절차를 더한 판)
- 관측: **Claude(PC 1 백엔드 세션)**, 2026-11-30 11:28~11:37 KST, 사용자 "응 시작해"
- 기준 버전: backend `85982b510`, pmart-config `902d253`(= GitHub main = 설정 서버가 읽는 판)
- 방법: **읽기만.** ES·Kafka·Connect·pgvector·컨테이너 상태를 조회했고, 아무것도 바꾸지 않았다(재발행·재색인·재시작 없음). 문서·업무 레코드 원문은 꺼내지 않았다(ID 집합·건수·필드 이름만). 설정 서버 응답은 Vault 비밀이 섞이므로 읽지 않고, 같은 판의 설정 저장소 사본을 봤다.

## 1. 지시서와 달라진 사실

| 항목 | 지시서(v2) | 관측 |
|---|---|---|
| 설정 기준 | config HEAD `6be34f8` | 운영은 **`902d253`**. `6be34f8` 은 main 의 **41개 커밋 전**(새 RAG 설정·게이트웨이 `/rag-searches` 경로·`{cipher}` 삭제 전). 지시서 §4.4 의 "Codex 사본과 시험 사본이 다름"은 이 때문 |
| rag-operator 651청크 | 651 | **ACTIVE 650 + RETIRED 1**. pgvector 활성 650 과 같다 |
| 검색 ES 보안 | 언급 없음 | **`xpack.security.enabled=false`** — pc3 `9200` 에 인증 없이 읽힌다(이번 관측도 인증 없이 함). ES 8.18.0, heap 최대 768MB(사용 24%), 디스크 여유 약 1TB |
| 서비스 가동 | 48 가동·2 중지(전달 관측) | 컨테이너로 다시 확인 — 50개 중 48 Up, ai-assistant·customer-assistant 만 Exited(11-29 중지) |
| search-* 건수 | "21,633 등" | search-log 21,633 · search-recent 45 · search-terms 1,287 · search-synonym-rules 2 |

## 2. 실제 누락 vs 미연결 (따로 센다)

**실제 누락(있어야 할 사본이 빠짐) — 이번 관측에서 0건**
- 문서: ES ACTIVE chunkId 집합 = pgvector 활성 chunkId 집합(운영자 650·고객 197). 벡터 없음 0, 고아 0, 본문 해시 차이 0. 모델 `ollama:qwen3-embedding:0.6b`(판 `ac6da0dfba84`), 1024차원, 한 종류뿐. 비활성 벡터 41·16 은 퇴역분.
- 상품: `products` 505 모두 `semanticHash` 있음(없음 0), 모델 `qwen3-embedding:0.6b+qwen3:4b` 505, 벡터 차원 1024, 판매 상태 ON_SALE 496·TEMPORARILY_SOLD_OUT 9. (게시 상품 원천 집합과의 차집합은 product DB 를 읽어야 해서 하지 않았다.)
- 상품 색인 소비(`search-index-logstash-v11`, 토픽 5개) 지연 0, `search-index.DLT` 0건.
- 오류 토픽(`error.<토픽>.<소비 그룹>`) 107개 모두 0건.
- → 지시서 §4.1·4.2 의 두 결함은 **코드 결함으로는 있고**(대조가 문서 해시만 봄, 상품 작업이 벡터 존재를 안 봄 — 코드 확인), **지금 운영 누락은 없다.**

**미연결(경로가 아예 없음)**
- **`mfc.lot-stock.v1` 소비 그룹 0** — 발행 203건(처음부터 남아 있음)인데 아무도 읽지 않는다. `mfc-lots` 인덱스 없음.
- 소비 그룹 0 토픽: `commerce.cart.v1`(26,167건), `platform.center.v1`, `delivery.serviceability.v1`.
- 주문·결제·클레임·배송·고객·재고 원장 등 업무 인덱스 없음(§3 표).
- `cdc.location.v1`·`cdc.quality.v1` 토픽 없음 — 커넥터가 첫 발행 때 토픽을 만드는 설정(`topic.creation.default.*`)이라 **아직 한 번도 발행되지 않았다**는 뜻. outbox 행은 쓰자마자 지우는 방식(`OutboxWriter`)이라 DB 행 수로는 확인할 수 없다.

## 3. 초기 적재(백필)에 바로 걸리는 사실 — Kafka 로 과거를 다시 만들 수 없다

- 브로커 기본 보존 **7일**(`log.retention.hours=168`). 보존 무제한은 `commerce.product.v1`·`commerce.pricing.v1`·`mfc.sku-handling.v1` 셋뿐, `commerce.sku-display-discount.v1` 은 압축(키별 최신).
- 앞부분이 이미 지워진 업무 토픽 27개(괄호 = 파티션 합 처음 / 끝 오프셋) — 예: `order.order.v1`(처음 318 / 끝 554), `delivery.delivery.v1`(519 / 1,077), `mfc.inventory.v1`(1,340 / 14,122), `order.payment.v1`(85 / 154), `order.claim.v1`(92 / 205).
- → 주문·배송·결제·재고 투영의 초기 집합은 **소유 서비스의 스냅샷·내보내기·재발행**이 필요하다(지시서 단계 D 와 같은 결론, 이번에 수치로 확인). 재발행 API 가 있는 것은 LOT(`/internal/lot-stock-republications`)뿐임을 단계 C 전에 서비스별로 확인해야 한다.
- 이벤트 필드(계약 기준): `OrderConfirmed` 에 주문번호·계정·센터·행(상품명·SKU·수량·단가)·금액이 있다. `DeliveryCreated` 에는 고객 계정이 없고 주소 원문도 없다(주소 참조만) → 배송 문서의 고객 범위는 주문 문서와 orderId 로 이어야 한다. 재고는 `InventorySnapshotPublished`(H/Q/E/R/A·LOT)와 `MfcStockAvailable` 이 `mfc.inventory.v1` 로 나간다.

## 4. 41개 영역 운영 상태

토픽은 지시서 부록 A 의 "대표 이벤트"를 이벤트 계약의 토픽으로 바꾼 것이다(대표 이벤트 밖의 토픽은 빠질 수 있다). 소비 그룹 수에서 설정 버스(`springCloudBus`)는 뺐다. "보관 건수"는 지금 브로커에 남은 메시지 수다.

| 영역 | 담당 서비스 | 없는 서비스 | 토픽(보존·보관 건수·소비 그룹 수) | ES·벡터(관측) | 판단 |
|---|---|---|---|---|---|
| A01. 상품 기준정보 | product-service | - | `commerce.product.v1` 보존 무제한·보관 5709건·소비 7 | `products`(→v11) 505, 벡터 505 | 연결됨(상품 검색 경로) — 새 질문 경로 미연결 |
| A02. 상품 콘텐츠·표시정보 | product-content-service | - | `commerce.product.v1` 보존 무제한·보관 5709건·소비 7 | `products` 안 콘텐츠 필드(Logstash가 콘텐츠 API로 보강) | 일부 연결 |
| A03. 가격·할인·쿠폰 | pricing-service, promotion-service | - | `commerce.coupon.v1` 보존 7일·보관 4건·소비 1<br>`commerce.pricing.v1` 보존 무제한·보관 508건·소비 3<br>`commerce.sku-display-discount.v1` 압축(키별 최신)·보관 346건·소비 2 | `sku-prices` 504·`sku-discounts` 331·`products.basePrice` | 일부 연결 — 쿠폰·견적 투영 없음 |
| A04. 전시·탐색·검색 | storefront-service, search-service | - | `commerce.product-ranking.v1` 보존 7일·보관 3512건·소비 1 | `products`·`search-*` 4개 | 일부 연결 — 진열·배너 투영 없음 |
| A05. 고객 계정·프로필 | customer-service | - | `commerce.customer.v1` 보존 7일·보관 396건·소비 5 | 없음 | 미연결(투영 없음) |
| A06. 장바구니·관심 상품 | cart-service, customer-service | - | `commerce.cart.v1` 보존 7일·보관 26167건·소비 0 | 없음 | 미연결 — `commerce.cart.v1` 소비자 0 |
| A07. 주문·주문행 | order-service | - | `order.order.v1` 보존 7일·보관 236건·소비 9 | 없음 | 미연결(투영 없음) |
| A08. 결제·환불 거래 | payment-service | - | `order.payment.v1` 보존 7일·보관 69건·소비 4 | 없음 | 미연결(투영 없음) |
| A09. 취소·반품·교환 | claim-service | - | `order.claim.v1` 보존 7일·보관 113건·소비 5 | 없음 | 미연결(투영 없음) |
| A10. 리뷰·고객 평가 | review-service | - | `commerce.review.v1` 보존 7일·보관 614건·소비 2 | `products` 평점·리뷰 수 집계만 | 일부 연결 — 본문 투영 없음 |
| A11. 센터 기준정보 | center-master-service | - | `platform.center.v1` 보존 7일·보관 16건·소비 0 | 없음 | 미연결 — `platform.center.v1` 소비자 0 |
| A12. 센터 공간·설비 | cdc-location-service, mfc-location-service | - | `cdc.location.v1` 토픽 없음<br>`mfc.location.v1` 보존 7일·보관 85242건·소비 1 | 없음 | 미연결 — `cdc.location.v1` 발행 기록 없음 |
| A13. 재고·LOT·수불 원장 | cdc-inventory-service, mfc-inventory-service | - | `cdc.inventory.v1` 보존 7일·보관 39건·소비 2<br>`mfc.lot-stock.v1` 보존 7일·보관 203건·소비 0<br>`mfc.sku-handling.v1` 보존 무제한·보관 2524건·소비 2 | `sku-handlings` 504·`products.carriedMfcIds`만 | 일부 연결 — **`mfc.lot-stock.v1` 소비자 0**(발행 203건, 투영 없음) |
| A14. 입고·수령·적치 | cdc-inbound-service, mfc-inbound-service | - | `mfc.inbound.v1` 보존 7일·보관 23건·소비 2 | 없음 | 미연결(투영 없음) |
| A15. 출고·피킹·패킹·인계 | cdc-outbound-service, mfc-fulfillment-service | - | `cdc.outbound.v1` 보존 7일·보관 68건·소비 1<br>`mfc.fulfillment.v1` 보존 7일·보관 462건·소비 7 | 없음 | 미연결(투영 없음) |
| A16. 작업 인력·처리 여력 | mfc-capacity-service, cdc-outbound-service | - | `mfc.capacity.v1` 보존 7일·보관 118건·소비 3 | 없음 | 미연결(투영 없음) |
| A17. 품질·격리·폐기 | cdc-quality-service, mfc-quality-service | - | `cdc.quality.v1` 토픽 없음<br>`mfc.quality.v1` 보존 7일·보관 1건·소비 3 | 없음 | 미연결 — `cdc.quality.v1` 발행 기록 없음 |
| A18. 수요예측·보충·배분 | mfc-inbound-service, mfc-inventory-service, demand-planning-service, replenishment-service | demand-planning-service, replenishment-service | `mfc.inbound.v1` 보존 7일·보관 23건·소비 2 | 없음 | 원천 일부 없음(서비스 2개 없음, mfc-inbound 임시 담당) |
| A19. 공급사·구매조달 | supplier-service, procurement-service | supplier-service, procurement-service | 이벤트 참조 없음/토픽 미기재 | 없음 | **원천 없음**(서비스 2개 없음) |
| A20. 간선 차량·기사·운송사 | fleet-service | - | 이벤트 참조 없음/토픽 미기재 | 없음 | 미연결(투영 없음, 이벤트 참조 없음) |
| A21. 간선 운송 계획·수행 | transport-planning-service, transport-execution-service, transport-routing-service | transport-routing-service | `tms.trip.v1` 보존 7일·보관 8건·소비 1 | 없음 | 미연결 — routing 서비스 없음 |
| A22. 콜드체인·온도 관측 | cold-chain-service | cold-chain-service | 이벤트 참조 없음/토픽 미기재 | 없음 | **원천 없음**(서비스 없음) |
| A23. 배송 권역·가능 조건·슬롯 | delivery-serviceability-service, delivery-capacity-service | - | `delivery.serviceability.v1` 보존 7일·보관 4건·소비 0<br>`delivery.slot.v1` 보존 7일·보관 0건·소비 1 | 없음 | 미연결 — `delivery.serviceability.v1` 소비자 0 |
| A24. 라이더 신원·활동·자격 | rider-service | - | `delivery.rider.v1` 보존 7일·보관 80건·소비 3 | 없음 | 미연결(투영 없음) |
| A25. 배차·배송·회수 수행 | delivery-dispatch-service, delivery-execution-service | - | `delivery.delivery.v1` 보존 7일·보관 558건·소비 12 | 없음 | 미연결(투영 없음) |
| A26. 위치·이동·도착 예측 | delivery-tracking-service | - | `delivery.tracking.v1` 보존 7일·보관 101건·소비 2 | 없음 | 미연결(투영 없음) |
| A27. 라이더 수입·정산·보상 | delivery-execution-service | - | `delivery.delivery.v1` 보존 7일·보관 558건·소비 12 | 없음 | 미연결(투영 없음) |
| A28. 직원·조직·고용 | hr-service | - | `platform.employee.v1` 보존 7일·보관 340건·소비 3 | 없음 | 미연결(투영 없음) |
| A29. 인증·접근권한 | auth-service, employee-auth-service, rider-auth-service | - | `platform.auth.v1` 보존 7일·보관 227건·소비 3<br>`platform.subject-block.v1` 보존 7일·보관 298건·소비 1 | 없음 | 대상 제외(비밀) + 상태만 후보 — 투영 없음 |
| A30. 승인·정책 변경 | approval-service | - | `platform.approval-receipt.v1` 보존 7일·보관 677건·소비 1<br>`platform.approval.v1` 보존 7일·보관 699건·소비 13 | 없음 | 미연결(투영 없음) |
| A31. 고객상담·운영 사건 | case-service | - | `platform.case.v1` 보존 7일·보관 39건·소비 7 | 없음 | 미연결(투영 없음) |
| A32. 알림·메시지 전달 | notification-service | - | `delivery.delivery.v1` 보존 7일·보관 558건·소비 12<br>`order.order.v1` 보존 7일·보관 236건·소비 9<br>`platform.case.v1` 보존 7일·보관 39건·소비 7 | 없음 | 미연결(투영 없음) |
| A33. 감사·변경 추적 | audit-service | - | 이벤트 참조 없음/토픽 미기재 | 없음 | 미연결 — 일반 감사 조회 미구현(빈 컨트롤러) |
| A34. 업무 지식·정책 문서 | integration-service, chunking-service, embedding-service, ai-assistant-service, customer-assistant-service | - | `platform.approval.v1` 보존 7일·보관 699건·소비 13 | `rag-operator`(→v2) ACTIVE 650·RETIRED 1, `rag-customer`(→v2) 197 / pgvector 활성 650·197 | **연결됨** — 청크 누락·고아·해시 차이 0. 옛 도우미 DB 문서는 별도 원천(서비스 중지) |
| A35. 기술·개발·운영 문서 | integration-service, chunking-service | - | 이벤트 참조 없음/토픽 미기재 | 없음(문서 수집 범위 밖) | 미연결 |
| A36. 이미지·첨부·증빙 파일 | product-content-service, review-service, case-service, delivery-execution-service, mfc-quality-service | - | 이벤트 참조 없음/토픽 미기재 | 없음 | 미연결(파일 원문 추출 없음) |
| A37. 검색·AI 파생 데이터 | search-service, embedding-service, rag-query-service, ai-assistant-service, customer-assistant-service | - | 이벤트 참조 없음/토픽 미기재 | 검색·벡터 저장소 자체 | 해당(파생 데이터) — 결함 2건 별도(§2) |
| A38. 이벤트·연동·처리 상태 | order-orchestration-service | - | `order.saga.v1` 보존 7일·보관 170건·소비 1 | 없음 | 미연결 — 커넥터 41개 RUNNING·오류 토픽 0건 |
| A39. 설정·인프라·관측 | 파일·플랫폼/운영 저장소 | - | 이벤트 참조 없음/토픽 미기재 | 없음(로그는 별도 `es-logs`) | 대상 제외(비밀) + 상태만 후보 |
| A40. 통계·분석·예측 결과 | order-service, case-service, delivery-execution-service, storefront-service, mfc-inbound-service | - | `commerce.product-ranking.v1` 보존 7일·보관 3512건·소비 1 | 없음 | 미연결(통합 분석 체계 없음) |
| A41. 시뮬레이션·테스트 데이터 | 파일·플랫폼/운영 저장소 | - | 이벤트 참조 없음/토픽 미기재 | 없음 | 미연결(운영 데이터와 분리) |

## 5. 배포본 ↔ 코드

| 서비스 | 배포 이미지의 커밋 | HEAD 와 코드 차이 |
|---|---|---|
| rag-query-service | `39d45f53b`(= main `f183b8f52` 와 같은 내용) | 없음 |
| search-service | `c7c77f901` | 없음 |
| integration·chunking·embedding-service, mfc-inventory-service | `3c8b26fed` | 없음 |

→ §4.1·4.2 결함 코드는 지금 운영에서 도는 코드와 같다.

## 6. 이번에 하지 않은 것 · 다음 확인

- product·order 등 업무 DB 를 읽어 원천 집합과 ES 를 대조하는 일(상품 게시 집합 차집합 포함) — 업무 DB 읽기라 범위를 정한 뒤 한다.
- 각 서비스의 스냅샷·재발행 API 유무 목록(단계 D 선행).
- 옛 도우미 두 서비스의 기능 목록(지시서 A2-5) — 계약 파일로 확인 가능, 서비스는 켜지 않는다.
- pc3 ES·pc2 Ollama 자원 측정(단계 E) — 이번에는 heap·디스크만 봤다.
- Kafka 커넥터는 41개 모두 connector·task RUNNING(11:28). 커넥터가 없는 9개(ai-assistant·customer-assistant·backoffice-bff·chunking·embedding·integration·rag-query·search·fulfillment-routing)는 outbox 가 없는 서비스다.

## 7. 단계 A 나머지 (A-3·A-4·A-5, 11:40~11:55)

### A-5 이미 있는 투영의 원천 대조 — 업무 DB 를 ID·건수만 읽음
| 투영 | 원천 | 결과 |
|---|---|---|
| `products` 505 | product_service `product` 505 | ES 에 없음 0 · 원천에 없음 0 · `current_version` ≠ `productVersion` 0 · 판매 상태 다름 0 |
| `sku-prices` 504 | product_service `sku` 505 | 빠진 1개 `E-00000504` 는 **원천 pricing `price_version` 에도 0건** |
| `sku-handlings` 504 | 같음 | 같은 SKU — **원천 mfc_inventory `center_sku_handling` 에도 0건** |
| `sku-discounts` 331 | promotion_service `sku_display_discount` 331 | 빠짐 0 · 남음 0 · `seq` 다름 0 |
| 문서 청크 | (§2) | 빠짐 0 |

→ **투영 누락 0.** `E-00000504` 는 투영 문제가 아니라 원천 자료 공백이다(상품은 ON_SALE·SKU ACTIVE 인데 가격·취급 센터가 없음, 상품 문서도 `basePrice` 없음·`carriedMfcIds` 빈 목록). 고칠지는 상품 데이터 담당이 정한다 — 이번에 바꾸지 않았다.

### A-3 첫 구현 후보의 이벤트 충분성(계약 기준)
공통: 봉투(`_envelope`)에 `aggregateId`·`aggregateVersion`·`occurredAt`·`schemaVersion` 이 있어 역순·중복 방어 근거가 된다.

| 투영 후보 | 이벤트에 있음 | 없음 → 필요한 것 |
|---|---|---|
| 주문 | `OrderConfirmed`: 주문번호·`accountId`·`mfcId`·행(상품명·SKU·수량·단가)·금액·도착 창. 이후 `OrderPreparationStarted`·`OrderPartiallyDelivered`·`OrderCompleted`·`OrderCancelled`·`OrderLineQuantityChanged`·`OrderExpired` | 상태 스냅샷 이벤트는 없다 — 상태는 이벤트 순서로 계산. 확정 전(초안·결제 대기) 주문은 `OrderDraftCreated` 뿐 |
| 결제·환불 | 결제 시도 ID·금액·결과·`orderRef` | **고객 계정 없음** → 주문과 `orderRef` 로 잇는다 |
| 클레임 | `claimId`·`orderId`·행·사유·결정·환불 의도 | **고객 계정 없음**(일부 `ReturnFeePaymentRequested`·`ReturnRecoveryFailed` 만 `accountId`) → 주문과 잇는다 |
| 배송 | `deliveryId`·`orderId`·`riderId`·`mfcId`·상태 사건·ETA | **고객 계정 없음**, 주소 원문 없음(참조만) → 고객 범위는 주문과, 라이더 범위는 `riderId` |
| MFC LOT | LOT·SKU·상품명·바코드·기한·H/Q/E/R·위치·`retainUntil`·version, 키 `mfcId:lotId` | 예약(R)만 바뀌면 발행하지 않음(지시서 §4.3) |

### 초기 적재 수단(계약의 내부 재발행·스냅샷 API)
있음: mfc-inventory `lot-stock-republications`·`sku-handling-republications`·`snapshots`, cdc-inventory `snapshots`, mfc-location `location-republications`, mfc-capacity `capacity-snapshots`, product-content `{productId}/snapshot`, storefront `ranking-signal-republications`.
**없음: 주문·결제·클레임·배송·고객.** 토픽 보존 7일이라(§3) 이 다섯은 소유 서비스에 재발행(또는 내보내기) API 를 먼저 요청해야 초기 적재를 할 수 있다.

### A-4 문서 단위(제안 — 단계 C 설계에서 확정)
주문 = 주문 1건(행은 안에 중첩, 행 단위 집계가 필요하면 별도) · 결제 = 결제 시도 1건 · 클레임 = 클레임 1건 · 배송 = 배송 1건 · LOT = `mfcId:lotId`(이벤트 키와 같게). 서로 다른 단위끼리 건수로 누락을 세지 않는다.

## 재현 (읽기만)

```bash
curl -s "http://192.168.0.222:9200/_cat/indices?v&s=index"                      # 인덱스·건수
curl -s "http://192.168.0.222:8083/connectors?expand=status"                    # 커넥터·task 상태
ssh pmart-pc2 "docker exec pmart-lan-kafka-1-1 /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka-1:9092 --describe --exclude-internal"
ssh pmart-pc2 "docker exec pmart-lan-kafka-1-1 /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka-1:9092 --describe --all-groups"
ssh pmart-pc2 "docker exec pmart-lan-kafka-1-1 /opt/kafka/bin/kafka-get-offsets.sh --bootstrap-server kafka-1:9092 --time -1"   # -2 = 처음
ssh pmart-pc2 "docker exec pmart-lan-rag-pgvector-1 psql -U pmart -p 15433 -d embedding_service -At -c \"select chunk_id from chunk_vector where access_scope='OPERATOR' and is_active\""
```
