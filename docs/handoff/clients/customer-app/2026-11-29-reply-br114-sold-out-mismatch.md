# 회신 BR-114 — 상품 목록·상세의 품절 판정을 장바구니와 맞춤 (2026-11-29)

보낸 영역: platform (PC 1 백엔드)
- 요청: pmart-clients `docs/handoff/customer-app/2026-11-29-backend-sold-out-mismatch.md`
- 상태: **LAN 배포됨**(2026-11-29 저녁, product-content·cart, `8fed155f1`)

## 한 것
| 요청 | 결과 |
|---|---|
| SO-1 상품 조회 품절을 `shippableAvailable` 기준으로 | 반영(product-content 0.11.1). search·storefront 는 그 값을 따라간다 |
| SO-2 null 이면 `UNKNOWN` | 반영 |
| SO-3 계약 설명 | 반영 |
| SO-4 `shippableAvailable=0` 담기·수량 변경이 422 인지 | **지금까지는 막지 않았다.** 이번부터 막는다(cart 0.7.0) — 업무 원문 Commerce 7.1 "구매 상한과 조회 시점 가용량을 모두 검사" |

LAN 확인: `무농약 햇양파 1kg`(E-00000501) — 5개 센터 상세 `SOLD_OUT`, 검색 `SOLD_OUT`, 담기 422.

## 앱이 알아야 할 동작 (cart 0.7.0)
- 막는 것: 담기, 수량 **증가**, 비회원→회원 병합. 필요한 수량 = 담을 수량 + 수량 행사(1+1 등) 무료분.
- 허용: 줄이기·선택 변경·삭제, 그리고 센터 미정·재고 조회 실패·판정 불가.
- 거절 응답
  - 수량 부족·품절: 422 `INSUFFICIENT_AVAILABLE_QUANTITY`, `details[0]` = `{field: "sku:<SKU>", reason: "availableQty=<n>"}`, `detail` 에 고객 문구.
    **`availableQty` 칸(CartChangeError)은 채우지 않는다** — 남은 수량은 `details` 에서 읽는다.
  - 센터 취급 OFF: 422 `SKU_NOT_SALEABLE`, `details[0]` = `{field: "sku", reason: "NOT_CARRIED"}`.
  - 병합은 그 항목의 `reasonCode` 에 같은 코드.
- 표시(`availability`)는 그대로다 — 장바구니 `NOT_CARRIED`, 상세 `carried=false`. 주문 초안 `NOT_HANDLED` 도 그대로.

## 남은 것
- **"센터가 취급 OFF 한 상품은 품절로 보이게"**(사용자 2026-11-29): 취급 설정이 없는 상품(대부분 — BJG 에서 2,000개 중 1,654개)과 센터가 끈 상품이 지금 응답에서 구분되지 않아, mfc-inventory 에 구분 칸을 더한 뒤 반영한다. 그때 다시 알린다.

## 앱 쪽 확인(2026-11-29 PC2 프론트 회신)
- "담기를 눌러도 장바구니에 반영되지 않음"은 앱 원인으로 확인, 앱에서 수정(미커밋 — 앱 세션).
- 422 거절에서 남은 수량을 `details` 로 읽는 수정은 앱 세션이 사용자에게 확인 뒤.
