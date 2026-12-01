"""지시서 1011 §10.1 최소 회귀 평가 — LAN 게이트웨이로(2026-12-01, PC 1 백엔드).

정답은 모델 지식이 아니라 상품 정본(카테고리)·업무 정의(가격 조건 = 기본가, 의도 = 응답 모양)로 본다.
  - 상품: 카테고리 낱말 검색의 Precision@10(결과 카테고리 경로 첫 이름이 기대 분류인 비율), 끝 판정(ES/VECTOR) 비율
  - 조건: 가격 조건 검색의 조건 위반(기본가가 범위 밖) 건수
  - 의도·응답: 질문 → exit·orders·orderPolicy·comparison 모양
  - 접근: 직원 토큰으로 고객 주문 목록 403, 고객 토큰 200
  - 지연: 경로별 p50·p95(같은 질의 반복)

고객 토큰은 개발용 발급(허용 목록 계정 bhj0310 — 주문 0건, 조회만). 질문·답 원문은 결과 파일에 남기되 토큰은 남기지 않는다.

    python -X utf8 deploy/lan/checks/hybrid_1011_eval.py <out_dir> [repeat=5]
"""

import json
import os
import statistics
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import staff_auth  # noqa: E402

GW = staff_auth.GW
AUTH = os.environ.get("PMART_AUTH_URL", "http://192.168.0.40:8501/api/v1")
ACCOUNT = os.environ.get("PMART_CUSTOMER_ACCOUNT", "CU-ff4e77f7-7119-4ef6-bc6b-526fc5911267")
MFC = os.environ.get("PMART_EVAL_MFC", "MFC-BJG-01")

CATEGORY_QUERIES = [  # 검색어, 기대 최상위 분류(상품 정본 카테고리 경로 첫 이름)
    ("라면", "라면·면"), ("매운 라면", "라면·면"), ("국물 라면", "라면·면"), ("매운라면", "라면·면"),
    ("저렴한 라면", "라면·면"), ("맛있는 라면", "라면·면"), ("우유", "우유·유제품"), ("저지방 우유", "우유·유제품"),
]
PRICE_QUERIES = [("매운 라면 3천 원 이하", None, 3000), ("라면 5천원 이하", None, 5000), ("우유 2천원 미만", None, 1999),
                 ("한우 1만원 이상", 10000, None), ("과자 1천~3천원", 1000, 3000)]
INTENT_CASES = [  # 질문, 기대(모양)
    ("내 주문 목록 보여줘", "ORDER_LIST"), ("지난달 취소된 주문", "ORDER_LIST"), ("최근 7일 주문 내역", "ORDER_LIST"),
    ("반품 기간이 얼마나 돼요?", "POLICY"), ("주문 취소는 어떻게 하나요?", "POLICY"),
    ("농심 신라면 120g 5입이랑 진라면 차이가 뭐예요?", "COMPARE"), ("신라면이랑 진라면 비교", "COMPARE"),
]


def customer_token():
    req = urllib.request.Request(
        f"{AUTH}/internal/dev-customer-tokens", json.dumps({"accountId": ACCOUNT}).encode(),
        {"Content-Type": "application/json", "Idempotency-Key": str(uuid.uuid4()),
         "X-Source-System": "customer-app", "X-Device-Id": "pc1-1011-eval"}, method="POST")
    return json.loads(urllib.request.urlopen(req, timeout=15).read())["accessToken"]


def timed(req):
    t = time.perf_counter()
    try:
        r = urllib.request.urlopen(req, timeout=120)
        body, status, headers = r.read(), r.status, r.headers
    except urllib.error.HTTPError as e:
        body, status, headers = e.read(), e.code, e.headers
    return status, body, headers, (time.perf_counter() - t) * 1000


def pct(xs, p):
    xs = sorted(xs)
    if not xs:
        return None
    k = max(0, min(len(xs) - 1, int(round(p / 100 * (len(xs) - 1)))))
    return round(xs[k], 1)


def main():
    out_dir = sys.argv[1]
    repeat = int(sys.argv[2]) if len(sys.argv) > 2 else 5
    os.makedirs(out_dir, exist_ok=True)
    lat = {"product": [], "product_vector": [], "rag": [], "orders": []}
    rows = {"category": [], "price": [], "intent": [], "access": []}

    # 상품 — Precision@10·끝 판정
    exits = {"ES": 0, "VECTOR": 0, "OTHER": 0}
    for q, want in CATEGORY_QUERIES:
        for i in range(repeat):
            u = GW + "/search/products?" + urllib.parse.urlencode({"q": q, "mfcId": MFC, "size": 10})
            st, body, h, ms = timed(urllib.request.Request(u))
            ex = h.get("X-Pmart-Search-Exit") or ""
            (lat["product_vector"] if ex.startswith("VECTOR") else lat["product"]).append(ms)
            if i == 0:
                items = json.loads(body).get("items", []) if st == 200 else []
                top = [(it.get("categoryPath") or ["?"])[0] for it in items]
                hit = sum(1 for c in top if c == want)
                rows["category"].append({"query": q, "status": st, "exit": ex, "returned": len(items),
                                         "precisionAt10": round(hit / len(items), 3) if items else None,
                                         "offCategory": [it["name"] for it in items if (it.get("categoryPath") or ["?"])[0] != want]})
                exits["ES" if ex.startswith("ES") else "VECTOR" if ex.startswith("VECTOR") else "OTHER"] += 1

    # 조건 — 가격 위반
    for q, lo, hi in PRICE_QUERIES:
        u = GW + "/search/products?" + urllib.parse.urlencode({"q": q, "mfcId": MFC, "size": 40})
        st, body, h, ms = timed(urllib.request.Request(u))
        b = json.loads(body) if st == 200 else {}
        items = b.get("items", [])
        bad = [it["name"] for it in items if it.get("basePrice") is None
               or (lo is not None and it["basePrice"] < lo) or (hi is not None and it["basePrice"] > hi)]
        rows["price"].append({"query": q, "status": st, "applied": b.get("appliedPriceRange"), "returned": len(items),
                              "violations": len(bad), "violating": bad[:5]})

    # 의도·응답 모양 — 고객 질문
    tok = customer_token()
    for q, want in INTENT_CASES:
        for i in range(max(1, repeat // 2)):
            req = urllib.request.Request(GW + "/rag-searches", json.dumps({"question": q}).encode(),
                                         {"Content-Type": "application/json", "Authorization": "Bearer " + tok,
                                          "Idempotency-Key": str(uuid.uuid4()), "X-Source-System": "customer-app",
                                          "X-Device-Id": "pc1-1011-eval"}, method="POST")
            st, body, h, ms = timed(req)
            lat["rag"].append(ms)
            if i == 0:
                b = json.loads(body) if st == 200 else {}
                if b.get("comparison"):
                    got = "COMPARE"
                elif b.get("exit") == "ORDER" and (b.get("orders") or {}).get("status") == "READY":
                    got = "ORDER_LIST"
                elif b.get("exit") == "ORDER":
                    got = "ORDER_STATUS"
                else:
                    got = "POLICY"
                rows["intent"].append({"question": q, "status": st, "expected": want, "got": got, "ok": got == want,
                                       "exit": b.get("exit"), "comparison": (b.get("comparison") or {}).get("status")})

    # 접근 — 주문 목록
    for i in range(repeat):
        st, body, h, ms = timed(urllib.request.Request(GW + "/orders", headers={"Authorization": "Bearer " + tok}))
        lat["orders"].append(ms)
    rows["access"].append({"case": "고객 토큰 GET /orders", "status": st, "expected": 200, "ok": st == 200})
    staff, _ = staff_auth.staff_token("seed-md")
    st, *_ = timed(urllib.request.Request(GW + "/orders", headers={"Authorization": "Bearer " + staff}))
    rows["access"].append({"case": "직원 토큰 GET /orders", "status": st, "expected": 403, "ok": st == 403})
    st, *_ = timed(urllib.request.Request(GW + "/orders"))
    rows["access"].append({"case": "토큰 없이 GET /orders", "status": st, "expected": 401, "ok": st == 401})

    summary = {
        "at": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "gateway": GW, "mfc": MFC, "repeat": repeat,
        "category": {"queries": len(rows["category"]),
                     "meanPrecisionAt10": round(statistics.mean([r["precisionAt10"] for r in rows["category"] if r["precisionAt10"] is not None]), 3),
                     "exits": exits},
        "price": {"queries": len(rows["price"]), "violations": sum(r["violations"] for r in rows["price"])},
        "intent": {"cases": len(rows["intent"]), "correct": sum(1 for r in rows["intent"] if r["ok"])},
        "access": {"cases": len(rows["access"]), "correct": sum(1 for r in rows["access"] if r["ok"])},
        "latencyMs": {k: {"n": len(v), "p50": pct(v, 50), "p95": pct(v, 95)} for k, v in lat.items()},
        "notVerified": [
            "주문이 있는 고객의 주문 목록·고른 주문 질문(orderPolicy) — 이 계정은 주문 0건(통합 시험·목포 시험 고객 그림자 비교로만)",
            "다른 고객 커서·범위 밖 센터 — 통합 시험으로만",
            "장애(임베딩 지연·생성 과부하·ES 오류) 주입 — LAN 에서 일부러 끊지 않음(통합 시험 HybridFallbackIT 등)",
            "SKU 옵션 차이 — LAN 상품이 모두 단일 SKU(MultiOptionAvailabilityIT 로만)",
            "Recall@K — 카테고리 전체 상품 수 대비 재현율은 이 표본에서 계산하지 않음",
        ],
    }
    json.dump(rows, open(os.path.join(out_dir, "rows.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    json.dump(summary, open(os.path.join(out_dir, "summary.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print(json.dumps(summary, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
