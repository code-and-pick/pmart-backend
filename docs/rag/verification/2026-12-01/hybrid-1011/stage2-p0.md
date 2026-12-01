# 지시서 1011 — 2단계 P0 결함 (2026-12-01, 진행 중)

| 항목 | 구현 | 시험 | 배포 | 실제 데이터 검증 |
|---|---|---|---|---|
| §3.3 생성 답 검사 | 끝(OllamaAnswer.check) | 단위 46 통과(새 OllamaAnswerCheckTest 6). **통합 시험 못 돌림 — PC 1 Docker Desktop 꺼짐** | 전(push 필요) | 전 |
| §3.2 할인 비교 | 끝(product_audit.py) | test_product_audit.py 5 통과(5,001 마지막 쪽 불일치 잡음 + 옛 size=5000 한 번 읽기는 놓침을 같이 확인) | 도구라 배포 없음 | LAN 재대조: 활성 할인 원천 0·ES 0, 505 SKU 비교 |
| §3.1 클라이언트 생성 경로 | 전 | 전 | 전 | 전 |

## §3.3 생성 답 검사 (hybrid-query OllamaAnswer)
- `grounded` 는 필수 boolean·명시적 true 만(전: 없으면 true). 없음·null·문자열 → `grounded_missing`, false → `not_grounded`.
- `answer` 비지 않은 문자열, `usedIds` 비지 않은 배열·모두 넘겨준 근거 D1…Dn 안(하나라도 밖이면 `citation_out_of_range` — 전: 모르는 ID 무시).
- 답의 수는 인용 근거에 있어야(`number_not_in_evidence`), 단위가 붙은 수는 같은 단위로(`number_unit_mismatch` — 3,000원 ↔ 3,000개).
- 문장에 인용 근거 하나에만 있는 낱말(조사 뗀 상품명 등)이 있으면 그 문장의 수·단위는 그 근거에 있어야(`number_from_other_evidence` — 상품 A 이름에 상품 B 가격).
- 탈락은 비식별 지표 `pmart.rag.generation.dropped{reason}`(질문·답 원문은 로그·지표에 없음), 탈락하면 지금처럼 근거만 돌려준다.
- 한계(문서에 남김): 한 문장에 두 대상을 나란히 쓰면 보수적으로 탈락할 수 있다. 수치 계산·비교는 §8.2 에서 코드가 만든 값으로 준다.
- "고치기 전 실패" 확인: 새 검사 함수(check)는 전에 없던 진입점이라 옛 코드로 같은 시험을 돌릴 수 없다 — 옛 accept 의 동작(grounded 기본 true·모르는 ID 무시·단위 무시)을 시험 이름에 적어 두었다.

## §3.2 할인 비교 (product_audit.py)
- 옛 `es_discounts()`(size=5000 한 번)를 지우고, `es_paged`(search_after 끝까지)로 읽은 전부를 `active_discounts`(지금 걸린 것만, 같은 SKU 문서가 둘 이상이면 덮어쓰지 않고 중복 목록) → `compare_discounts`(원천에만·ES 에만·값 불일치·중복은 VERIFICATION_UNAVAILABLE)로 **전체 SKU** 비교. 요약에 esTotal·esRead·esActive·esDuplicateSkus·sourceActive·comparedSkus.
- 시험(네트워크 없이 가짜 ES): 5,001건 마지막 쪽 값 불일치 발견 / 옛 방식은 5,000건만 읽어 놓침 / 0건·1,000·2,000 경계 / 원천에만·ES 에만·중복 / 끝난 할인 제외.

## 같이 찾아 고친 것 — 옛 센터 ID 가 검색 사본에 남아 상품에 되살아남
- 재대조에서 판매 중지한 화장지 2개의 ES 취급 센터가 `MFC-SEED-01`(11-24 R-46 에 MFC-BJG-01 로 바뀐 옛 ID)로 나옴.
- 원인: 검색 사본 `sku-handlings` 504 문서 중 **503** 에 옛 센터가 "취급 중"으로 남아 있었다. 상품 사건이 오면 Logstash 가 이 사본의 carriedMfcIds 를 상품에 다시 붙인다 — v12 재색인 때 products 만 고쳤고 사본은 그대로였다.
- 조치(파생 사본만, 업무 원천 변경 없음): `sku-handlings` update_by_query — centers 에서 옛 센터를 빼고 carriedMfcIds 를 켠 센터로 다시 계산(503 갱신, 실패 0), `products` 에서 옛 센터 제거(2 갱신). 뒤 확인: 두 색인 모두 옛 센터 0건.
- 남은 표시: 화장지 2개는 판매 중지 뒤 모든 센터 취급 OFF → `SOURCE_DATA_GAP:carriedMfcIds` 로 잡힘 — 판매 중지 상품의 정상 상태라 3단계 D 정리에서 분류를 바꾼다.
