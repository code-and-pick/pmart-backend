# 상품 전체 원천 전수 대조 (2026-12-01 02:07 KST — 지시서 v2 2026-11-30 20:51 §8)

- 사용자 "발행기 배포 → (다) 켜기 → §8 → BR-115 … 그냥 이순서로 다해줘".
- 도구: `deploy/lan/checks/product_audit.py`(읽기만). 원천 = 소유 서비스 API(product-service 목록 커서 끝까지·상세·카테고리 트리, product-content `include=search`, pricing `/prices`, mfc-inventory `/internal/availability-exports` 센터 5곳 끝까지, promotion `/internal/price-discounts`). 검색 = ES `products` 별칭(products-v12)·`sku-discounts`.
- 결과 원본: `before/audit.json`(상품별), `before/summary.json`.

## 기준
| 항목 | 값 |
|---|---|
| 원천 상품 | 505(6쪽, 중복 ID 0) · 게시 콘텐츠 505 · 대표 SKU 505 |
| 가격 | 설정 504 · 없음 1 |
| 센터×SKU 취급 행 | 2,525(센터 5 × SKU 505) |
| 카테고리 트리 | 판 13 · 노드 76 |
| 지금 걸린 할인 | promotion 0 · ES 0 |
| 검색 문서 | 505(원천에 없는 문서 0) |
| 임베딩 판 | qwen3-embedding:0.6b + qwen3:4b, 프롬프트 p2, 1024차원 |

## 결과 (검사 전 = 보완 후 — ES 쪽 보완 대상 없음)
| 분류(§8.3) | 수 | 내용 |
|---|---|---|
| ES_DOCUMENT_MISSING · ES_FIELD_MISSING · ES_VALUE_OR_VERSION_MISMATCH · ES_UNEXPECTED_OR_STALE | 0 | 버전·판매 상태·카테고리·대표 SKU·이름·콘텐츠 버전·설명·원산지·영양·알레르기·이미지·원재료·기본가·가격 버전·센터 취급·할인 |
| VECTOR_MISSING · VECTOR_INVALID · VECTOR_STALE | 0 | 원천 값으로 다시 계산한 입력 해시(SemanticRules.hash) = semanticHash 505/505, 차원·유한·0 벡터·모델 판 |
| **SOURCE_DATA_GAP** | 4 | ① `PRD-0737e3fa…`(B-00000006 [시험] 3겹 화장지 30롤)·`PRD-ec6557bf…`(B-00000007 [시험] 3겹 화장지 6롤) — 대표 카테고리 `t03-c01` 이 지금 발효 트리(판 13)에 없음(뒤 작업은 빈 경로로 벡터를 만듦) ② `PRD-219ca4ec…`(E-00000504 나랑드사이다 제로 1.5L) — 가격·센터 취급이 원천에 없음 |
| 깨끗한 상품 | 502 / 505 | |

- 원천 공백은 값을 지어내지 않는다(가격 0·임의 취급 없음) — 조치 주체: ① product-service(시험 상품 카테고리 재지정 또는 판매 중지) ② pricing·mfc-inventory(가격 등록·취급 결정) 또는 상품 정리.
- 앞선 차이(도구 기준 오류 — 바로잡음): 처음 실행에서 VECTOR_STALE:semanticModel 505 는 ES 형식이 "임베딩+꼬리표 모델"인 것을 도구가 임베딩 모델만 기대한 것.

## 다루지 못한 것(VERIFICATION_UNAVAILABLE — 숨기지 않음)
- **정렬 신호**(storefront 판매·평점 — products.salesWindow·ratingScore·ratingCount): 원천 내보내기 경로를 아직 대조 도구에 넣지 않음.
- aiTags 내용의 근거 검증(LLM 꼬리표가 상품 정보에 없는 속성을 넣었는지): 형식·개수만 뒤 작업이 거른다 — 사람 표본 검토가 필요.
- 재실행 확인: 도구는 읽기만 해 재실행해도 쓰기·모델 호출 0(같은 결과 두 번 — 02:06·02:10).
