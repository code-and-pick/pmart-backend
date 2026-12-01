# 백오피스 상품 판매 상태 변경 — X-Expected-Version 은 rowVersion 으로(2026-12-01)

보낸 영역: platform(PC 1 백엔드)
받는 앱: backoffice(web/backoffice — 상품 상세 화면)
계약: product-service 0.7.0(백엔드 main, push 대기 후 반영)

## 무엇이 문제였나
- `ProductDetailPage.tsx` 가 판매 상태 변경(`POST /products/{productId}/sale-state-changes`)에 `X-Expected-Version` 으로 상세의 `version` 을 보낸다(62·91행 `version: v.version` / `product.version`).
- 그런데 product-service 는 이 헤더를 **상품 행 버전(rowVersion)** 과 비교한다. `version` 은 승인 버전(스냅샷)이라, 판매 상태를 한 번 바꾸면(행 버전만 +1) 둘이 달라지고 **그 뒤 모든 판매 상태 변경이 409**(VERSION_CONFLICT)가 된다. 2026-12-01 화장지 판매 중지 때 실제로 걸렸다(상세 v3, 쓰기는 4 필요).
- 원인은 백엔드 쪽 — 상세 응답에 rowVersion 이 없어 화면이 맞는 값을 알 수 없었다.

## 바뀐 것(백엔드)
- `GET /products/{productId}`(version 파라미터 없는 현재 조회) 응답에 **`rowVersion`**(정수) 추가. 지정 버전 조회(`?version=n`)에서는 null.
- 계약 설명: 판매 상태 변경의 `X-Expected-Version` = 상세의 `rowVersion`(승인 버전 `version` 이 아님). rowVersion 은 승인 반영·판매 상태 변경마다 1 씩 오른다.
- 시험: RegistrationFlowIT — 판매 상태를 한 번 바꾼 뒤 version 으로 보내면 409, rowVersion 으로 보내면 200, 그 뒤 rowVersion +1.

## 화면에서 할 일(backoffice)
1. 계약을 product-service 0.7.0 으로 다시 생성(contracts.lock 갱신).
2. 판매 상태 변경 호출의 기대 버전을 `product.version` → **`product.rowVersion`** 으로.
3. 변경 뒤에는 상세를 다시 읽어 새 rowVersion 을 쓴다(연속 변경).
4. 화면에 보이는 "v3" 같은 버전 표시는 그대로 `version`(승인 버전)으로 둬도 된다.

화면 고칠 때까지는 판매 상태를 한 번 바꾼 상품의 다음 변경이 409 로 실패한다(백엔드가 version 도 받게 하면 동시 변경 보호가 사라져 그렇게 하지 않았다).
