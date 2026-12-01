"""정렬 신호 3층 대조(2026-12-01 지시서 0559 §4 — 작업 A). 읽기만: 데이터를 바꾸거나 재발행하지 않는다.

    python -X utf8 deploy/lan/checks/ranking_audit.py <결과 폴더>

층
  1. 원천 → storefront 입력: review-service 공개 리뷰 요약(상품마다) ↔ storefront review_rating(삭제 아님),
     order-service 주문 내보내기(O-14, 주문 줄마다 원래·출고 전 취소·반품 수량) ↔ storefront sku_sales_line(순 수량)
  2. storefront 입력 → 계산: 같은 정책(판매 창 30일·사전 개수 20·사전 평균 4.0, RankingRules 반올림)으로 기대값 ↔ product_ranking_signal
     판매 창은 "지금 − 30일"이라 시각에 따라 바뀐다 — 지금 기준과 마지막 일일 재계산(04:40 Asia/Seoul) 기준 둘 중 하나와 맞으면 통과
  3. 계산 → ES: product_ranking_signal ↔ products 의 ratingCount·ratingAverage·ratingScore·salesWindow·signalsVersion

storefront 표는 운영 읽기 조회(ssh → pc2 postgres, 읽기 SQL 만)로 읽는다 — 서비스 간 상시 연결이 아니다(출처를 결과에 남긴다).
고객 ID·주문 원문은 결과에 넣지 않는다(주문 줄 ID·SKU·수량만).
"""

import base64
import csv
import io
import json
import os
import ssl
import subprocess
import sys
import time
import urllib.parse
import urllib.request
from datetime import datetime, timedelta, timezone

HERE = os.path.dirname(os.path.abspath(__file__))
LAN = os.path.dirname(HERE)
ES = os.environ.get("PMART_SEARCH_ES", "https://192.168.0.222:9200")
ORDER = os.environ.get("PMART_ORDER", "http://192.168.0.34:8201/api/v1")
REVIEW = os.environ.get("PMART_REVIEW", "http://192.168.0.34:8108/api/v1")
WINDOW_DAYS, PRIOR_COUNT, PRIOR_MEAN = 30, 20, 4.0  # pmart-config storefront-service.yml ranking(실행 설정과 같은지 결과에 적는다)
KST = timezone(timedelta(hours=9))


def sql(query):
    """storefront DB 읽기 조회 — COPY ... TO STDOUT CSV."""
    cmd = ["ssh", "-o", "BatchMode=yes", "pmart-pc2",
           f'docker exec -i pmart-lan-postgres-1 psql -U pmart -p 15432 -d storefront_service -At -c "COPY ({query}) TO STDOUT WITH CSV"']
    out = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", check=True).stdout
    return list(csv.reader(io.StringIO(out)))


def get(url, retries=5):
    for i in range(retries):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={"X-Source-System": "pmart-audit"}), timeout=60) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            if e.code == 429 and i < retries - 1:
                time.sleep(1 + i)
                continue
            raise


def es_products():
    pw = open(os.path.join(LAN, ".secrets", "es-search-ops-read-password"), encoding="utf-8").read().strip()
    h = {"Authorization": "Basic " + base64.b64encode(f"pmart-ops-read:{pw}".encode()).decode(), "Content-Type": "application/json"}
    ctx = ssl.create_default_context(cafile=os.path.join(LAN, "tls", "pmart-lan-root-ca.crt"))
    out, after = {}, None
    fields = ["productId", "ratingCount", "ratingAverage", "ratingScore", "salesWindow", "signalsVersion", "representativeSku", "saleState",
              "salesWindowDays", "signalsComputedAtMs"]
    while True:
        body = {"size": 500, "sort": [{"productId": "asc"}], "_source": fields, "query": {"match_all": {}}}
        if after:
            body["search_after"] = after
        with urllib.request.urlopen(urllib.request.Request(f"{ES}/products/_search", data=json.dumps(body).encode(), headers=h), context=ctx, timeout=60) as r:
            hits = json.load(r)["hits"]["hits"]
        for x in hits:
            out[x["_source"]["productId"]] = x["_source"]
        if len(hits) < 500:
            return out
        after = hits[-1]["sort"]


def average(count, total):  # RankingRules.average — Math.round(sum*10/count)/10 (반올림: 0.5 올림)
    return None if count == 0 else int((total * 10.0 / count) + 0.5) / 10.0


def score(count, total):
    if count == 0:
        return None
    s = (PRIOR_COUNT * PRIOR_MEAN + total) / (PRIOR_COUNT + count)
    return int(s * 10_000 + 0.5) / 10_000.0


def ts(s):
    return datetime.fromisoformat(s.replace("Z", "+00:00")) if s else None


def main():
    out_dir = sys.argv[1]
    os.makedirs(out_dir, exist_ok=True)
    now = datetime.now(timezone.utc)
    last_run = now.astimezone(KST).replace(hour=4, minute=40, second=0, microsecond=0)
    if last_run > now.astimezone(KST):
        last_run -= timedelta(days=1)
    last_run = last_run.astimezone(timezone.utc)

    # storefront 표(읽기 조회)
    display = {r[0]: r[1] or None for r in sql("SELECT product_id, representative_sku FROM display_product")}
    reviews = sql("SELECT product_id, rating, deleted FROM review_rating")
    sales = sql("SELECT order_line_id, sku, confirmed_at, qty FROM sku_sales_line")
    signals = {r[0]: r for r in sql("SELECT product_id, rating_count, rating_average, rating_score, sales_window, window_days, version, published_at FROM product_ranking_signal")}
    es = es_products()

    rv = {}
    for pid, rating, deleted in reviews:
        if deleted == "f":
            c, s_ = rv.get(pid, (0, 0))
            rv[pid] = (c + 1, s_ + int(rating))
    sales_by_line = {r[0]: {"sku": r[1], "confirmedAt": ts(r[2]) if r[2] else None, "qty": int(r[3])} for r in sales}

    findings = []

    def f(layer, cls, key, field, source, target):
        findings.append({"layer": layer, "class": cls, "key": key, "field": field, "source": source, "target": target})

    # 층 1a — 리뷰: review-service 공개 요약 ↔ storefront
    products = sorted(set(es) | set(display) | set(rv))
    review_checked = 0
    for pid in products:
        try:
            r = get(f"{REVIEW}/products/{pid}/reviews?size=1")
        except urllib.error.HTTPError as e:
            f(1, "VERIFICATION_UNAVAILABLE", pid, "reviews", f"review-service {e.code}", None)
            continue
        review_checked += 1
        sm = r.get("summary") or {}
        src_count = sm.get("reviewCount", sm.get("count", sm.get("totalCount")))
        src_avg = sm.get("averageRating")
        c, s_ = rv.get(pid, (0, 0))
        if src_count is not None and src_count != c:
            f(1, "ES_VALUE_OR_VERSION_MISMATCH", pid, "reviewCount", src_count, c)
        if src_count is None and c:
            f(1, "VERIFICATION_UNAVAILABLE", pid, "reviewCount", "요약에 건수 없음", c)
        sf_avg = average(c, s_)
        if (src_avg or None) is not None and sf_avg is not None and abs(float(src_avg) - sf_avg) > 0.051:
            f(1, "ES_VALUE_OR_VERSION_MISMATCH", pid, "averageRating", src_avg, sf_avg)
        if (src_avg in (None, 0, 0.0)) != (sf_avg is None) and not (src_avg in (None, 0, 0.0) and c == 0):
            f(1, "ES_VALUE_OR_VERSION_MISMATCH", pid, "averageRating(none)", src_avg, sf_avg)

    # 층 1b — 주문: order 내보내기 ↔ storefront sku_sales_line(순 수량 = 원래 − 출고 전 취소 − 반품)
    exp_lines, after, pages = {}, None, 0
    while True:
        q = {"size": 500}
        if after:
            q["after"] = after
        page = get(f"{ORDER}/internal/order-search-exports?" + urllib.parse.urlencode(q))
        pages += 1
        for o in page.get("items", []):
            if not o.get("confirmedAt"):
                continue  # 확정 전 주문은 판매 집계 대상 아님
            for ln in o.get("lines", []):
                net = max(0, int(ln.get("originalQty") or 0) - int(ln.get("cancelledBeforeShipQty") or 0) - int(ln.get("returnedQty") or 0))
                exp_lines[ln["orderLineId"]] = {"sku": ln.get("sku"), "confirmedAt": ts(o["confirmedAt"]), "qty": net}
        after = page.get("nextCursor")  # 마지막 쪽이면 null
        if not after:
            break
    for lid, e in exp_lines.items():
        s_ = sales_by_line.get(lid)
        if s_ is None:
            if e["qty"] > 0:
                f(1, "ES_DOCUMENT_MISSING", lid, "sku_sales_line", e["qty"], None)
            continue
        if s_["sku"] != e["sku"]:
            f(1, "ES_VALUE_OR_VERSION_MISMATCH", lid, "sku", e["sku"], s_["sku"])
        if s_["qty"] != e["qty"]:
            f(1, "ES_VALUE_OR_VERSION_MISMATCH", lid, "qty", e["qty"], s_["qty"])
        if s_["confirmedAt"] and e["confirmedAt"] and abs((s_["confirmedAt"] - e["confirmedAt"]).total_seconds()) > 1:
            f(1, "ES_VALUE_OR_VERSION_MISMATCH", lid, "confirmedAt", e["confirmedAt"].isoformat(), s_["confirmedAt"].isoformat())
    for lid, s_ in sales_by_line.items():
        if lid not in exp_lines and s_["qty"] > 0:
            f(1, "ES_UNEXPECTED_OR_STALE", lid, "sku_sales_line", None, s_["qty"])

    # 층 2 — storefront 입력 → 계산(지금 기준 / 마지막 04:40 기준)
    def sales_at(sku, t):
        cut = t - timedelta(days=WINDOW_DAYS)
        return sum(v["qty"] for v in sales_by_line.values() if v["sku"] == sku and v["confirmedAt"] and v["confirmedAt"] >= cut)

    status = {"withSignal": 0, "noSignalNormal": 0, "noSignalButInputs": 0, "signalOlderThanNow": 0,
              "esProvenanceMissing": 0}
    for pid in products:
        c, s_ = rv.get(pid, (0, 0))
        sku = display.get(pid)
        want_now = (c, average(c, s_), score(c, s_), sales_at(sku, now) if sku else 0)
        want_run = (c, average(c, s_), score(c, s_), sales_at(sku, last_run) if sku else 0)
        sig = signals.get(pid)
        # 신호 자신의 계산 시각(published_at = 사건 computedAt, 지시서 1011 §4.3-6) 기준 기대값 — 04:40 추정보다 정확
        sig_at = ts(str(sig[7]).replace(" ", "T")) if sig is not None and sig[7] else None
        if sig_at is not None and sig_at.tzinfo is None:
            sig_at = sig_at.replace(tzinfo=timezone.utc)
        want_sig = (c, average(c, s_), score(c, s_), sales_at(sku, sig_at) if sku else 0) if sig_at else None
        if sig is None:
            if c == 0 and want_now[3] == 0 and want_run[3] == 0:
                status["noSignalNormal"] += 1  # 리뷰·판매 없음 — 신호를 내지 않는 게 정상(색인 기본값 = 없음)
            else:
                status["noSignalButInputs"] += 1
                f(2, "ES_DOCUMENT_MISSING", pid, "product_ranking_signal", list(want_now), None)
            continue
        status["withSignal"] += 1
        got = (int(sig[1]), float(sig[2]) if sig[2] else None, float(sig[3]) if sig[3] else None, int(sig[4]))
        if got != want_now and got != want_run and got != want_sig:
            f(2, "ES_VALUE_OR_VERSION_MISMATCH", pid, "signal",
              {"now": list(want_now), "lastRun": list(want_run), "atSignal": list(want_sig) if want_sig else None}, list(got))
        elif got != want_now:
            status["signalOlderThanNow"] += 1  # 계산 시점 기준으로는 맞음 — 다음 집계에서 바뀔 값(불일치 아님)
        if int(sig[5]) != WINDOW_DAYS:
            f(2, "ES_VALUE_OR_VERSION_MISMATCH", pid, "window_days", WINDOW_DAYS, int(sig[5]))

        # 층 3 — 계산 → ES
        d = es.get(pid)
        if d is None:
            f(3, "ES_DOCUMENT_MISSING", pid, "_doc", None, None)
            continue
        for k, v in (("ratingCount", got[0]), ("ratingAverage", got[1]), ("ratingScore", got[2]), ("salesWindow", got[3]), ("signalsVersion", int(sig[6]))):
            dv = d.get(k)
            if (dv is None and v is not None) or (dv is not None and v is None) or (dv is not None and v is not None and abs(float(dv) - float(v)) > 1e-9):
                f(3, "ES_FIELD_MISSING" if dv is None else "ES_VALUE_OR_VERSION_MISMATCH", pid, k, v, dv)
        # 출처 시각·집계 기간(2026-12-01 Logstash 부터). 그 전 사건으로 쓴 문서엔 없다 — 불일치가 아니라 "판정 근거 없음"으로 센다
        if d.get("signalsComputedAtMs") is None or d.get("salesWindowDays") is None:
            status["esProvenanceMissing"] += 1
        else:
            if int(d["salesWindowDays"]) != int(sig[5]):
                f(3, "ES_VALUE_OR_VERSION_MISMATCH", pid, "salesWindowDays", int(sig[5]), d["salesWindowDays"])
            if sig_at is not None and abs(int(d["signalsComputedAtMs"]) - int(sig_at.timestamp() * 1000)) > 1000:
                f(3, "ES_VALUE_OR_VERSION_MISMATCH", pid, "signalsComputedAtMs", sig_at.isoformat(), d["signalsComputedAtMs"])
    for pid, d in es.items():
        if pid not in signals and any(d.get(k) is not None for k in ("ratingCount", "ratingAverage", "ratingScore", "salesWindow")):
            f(3, "ES_UNEXPECTED_OR_STALE", pid, "signals", None, {k: d.get(k) for k in ("ratingCount", "salesWindow", "signalsVersion")})

    summary = {
        "at": now.isoformat(), "lastDailyRun": last_run.isoformat(),
        "policy": {"salesWindowDays": WINDOW_DAYS, "ratingPriorCount": PRIOR_COUNT, "ratingPriorMean": PRIOR_MEAN,
                   "source": "pmart-config storefront-service.yml ranking"},
        "sources": {"storefront": "운영 읽기 조회 ssh pmart-pc2 → storefront_service(display_product·review_rating·sku_sales_line·product_ranking_signal)",
                    "review": "review-service GET /products/{id}/reviews 요약", "order": f"order-service GET /internal/order-search-exports({pages}쪽)",
                    "es": "products(ops-read)"},
        "counts": {"products": len(products), "esDocs": len(es), "displayProducts": len(display), "reviewRowsActive": sum(c for c, _ in rv.values()),
                   "reviewCheckedProducts": review_checked, "exportConfirmedLines": len(exp_lines), "storefrontSalesLines": len(sales_by_line),
                   "signals": len(signals), **status},
        "byLayerClass": {},
    }
    for x in findings:
        k = f'{x["layer"]}:{x["class"]}:{x["field"]}'
        summary["byLayerClass"][k] = summary["byLayerClass"].get(k, 0) + 1
    with open(os.path.join(out_dir, "findings.json"), "w", encoding="utf-8") as fo:
        json.dump(findings, fo, ensure_ascii=False, indent=1, default=str)
    with open(os.path.join(out_dir, "summary.json"), "w", encoding="utf-8") as fo:
        json.dump(summary, fo, ensure_ascii=False, indent=1)
    print(json.dumps(summary, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
