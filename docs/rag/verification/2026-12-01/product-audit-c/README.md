# 작업 C — 전체 SKU·옵션·센터 검증 (2026-12-01, 지시서 0559 §6)

- 지시서: `docs/rag/product-search-es-first/directive-2026-12-01-0559-followup.md` — 순서 D → **C** → A → B(사용자 "진행순서대로 해줘")
- 기준: backend main f0eae24e9 이후, 상품 검색 = hybrid-query-service(같은 날 rag-query-service 에서 이름 바꿈), products 별칭 products-v12
- 도구: `deploy/lan/checks/product_audit.py`(읽기만 — 데이터를 바꾸거나 모델을 부르지 않는다). 결과 `before/audit.json`·`before/summary.json`

## 도구에서 고친 것 (§3)
| § | 전 | 후 |
|---|---|---|
| 3-1 | 대표 SKU(`skus[0]`)만 | 상품의 **전체 SKU** 를 가격·센터별 판매 가능까지 검사, 대표 SKU 는 따로(`representativePolicy` — product 계약에 대표 표시 칸이 없어 상세 첫 SKU) |
| 3-2 | 센터 5개를 코드에 박음 | **center-master 정본**(`GET /centers`)에서 운영 중 MFC 만 대상, 나머지는 제외 사유(`centers.excluded`) |
| 3-4 | "취급 켠 센터 없음"만 | 센터×SKU 마다 내보내기 행·ES 행 유무를 나눠 기록(둘 다 없음 = VERIFICATION_UNAVAILABLE, ES 만 없음 = ES_DOCUMENT_MISSING, 내보내기에 없음 = ES_UNEXPECTED_OR_STALE) |
| 3-5 | 할인 `size=5000` 고정 | `search_after` 로 끝까지(`discounts.esTotal`·`esRead`, 옛 상한에 걸렸는지 `oldFixedSize5000Capped`) |
| 3-6 | 검사 안 한 것도 "깨끗한 상품"에 | `notVerified`(정렬 신호·AI 태그·소유 서비스의 지금 취급 설정·다중 옵션)를 요약에 명시, `productsClean` 은 "찾은 문제 없음"일 뿐 |
| 3-8 | — | 수량은 0·NULL·없음을 그대로 비교(`availableQty`·`shippableAvailableQty`·`handlingEnabled`·`version`) |
| 3-10 | Python 해시가 Java 와 다를 수 있음 | `java_clip` — Java 와 같게(ASCII 공백만 접기, Java strip, UTF-16 400 단위 자르기·서로게이트 경계). **search-service `SemanticHashParityTest`** 가 9 사례(한글·탭·줄바꿈·NBSP·전각 공백·400 경계 이모지)로 Python 값 = Java 값을 확인 — **옛 Python 은 3 사례(nbsp·emoji_boundary·emoji_before)에서 달랐다**(지금 LAN 상품에는 그런 설명이 없어 결과에는 영향 없었음) |
| — | 의도적 제외 없음 | `INTENTIONAL`(사용자 결정: 나랑드사이다 제로 1.5L — 의도적으로 판매하지 않음), `PENDING_STOP`(화장지 시험 상품 2개 — 판매 중지 승인 대기) |

## 결과 (2026-12-01 오전, LAN)
| 영역 | 전체 대상 | 검사 | 통과 | 불일치 | 원천 공백 | 미검증 | 정책상 제외 |
|---|---|---|---|---|---|---|---|
| 상품 | 505 | 505 | 502 | 0 | 3상품 4건(아래) | 정렬·태그(작업 A·B) | 1상품(나랑드사이다) |
| SKU | 505(단일 SKU 505, 다중 0, SKU 없음 0) | 505 | 505 | 0 | — | — | — |
| 센터 | 6 | 6 | — | — | — | — | CDC01(CDC — MFC 재고 대상 아님) |
| 센터×SKU 판매 가능 | 2,525(MFC 5 × SKU 505) | 2,525 | 2,525 | 0 | 0 | 소유 서비스 지금 설정과의 대조(내보내기는 발행 값) | — |
| ES sku-availability | 2,530 | 2,530 | 2,525 상품 행 + 센터 `_checkpoint` 5 | 0 | — | — | — |
| 할인 | 0(지금 걸린 기간 할인 없음) | — | — | 0 | — | — | — |

- 원천 공백: 화장지 시험 상품 2개 — 카테고리 `t03-c01` 이 발효 트리에 없음(2건) + 판매 중지 승인 대기 표시(2건). 사용자 결정 (나) 판매 중지 → PRODUCT 승인 AP-e7f9b193·AP-aa2d1f63 대기.
- 나랑드사이다 제로 1.5L(E-00000504): 가격·취급 없음 → INTENTIONALLY_EXCLUDED(사용자 "의도적으로 판매하지 않는 상품으로 기록").

## 남은 것 (지원 완료로 표시하지 않음)
- **다중 SKU·옵션**: 지금 LAN 은 전부 단일 SKU라 실데이터로는 검증 끝. 다중 옵션 지원은 **미완** — product-content `ContentQueries.options` 는 SKU·옵션 1개일 때만 연결하고, hybrid-query `ProductAvailability.withCompleteness` 는 대표 SKU 만 본다. 상품에 여러 SKU 가 생기면 "기대 SKU 집합 vs 받은 집합" 비교와 옵션→SKU 명시 관계를 계약에 넣어야 한다(별도 작업).
- **취급 설정 정본 대조**: 내보내기(`/internal/availability-exports`)는 발행기가 마지막에 계산한 값이다. mfc-inventory 의 지금 취급 설정 표와 직접 맞춰 보는 읽기 경로는 없다(필요하면 소유 서비스에 내보내기를 더한다).
