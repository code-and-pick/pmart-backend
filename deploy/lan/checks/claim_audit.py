"""클레임 원천 ↔ 검색 사본 대조(2026-12-01 지시서 1011 클레임 연결 5단계).

claim-service 내보내기(GET /internal/claim-search-exports, 끝까지) ↔ ES claim-search(끝까지)를 클레임마다 비교한다:
없음(ES_DOCUMENT_MISSING)·남은 것(ES_UNEXPECTED_OR_STALE)·판(version)·상태·환불 진행·주문과 이어짐(linked)·공개(visibility).
주문 사본이 없어 아직 안 이어진 것(PENDING_LINK)은 따로 센다(문제 아님 — 다시 맞추기가 잇는다). 고객 ID 는 결과에 남기지 않는다.

    python -X utf8 deploy/lan/checks/claim_audit.py <out_dir>
"""

import base64
import json
import os
import ssl
import sys
import time
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
LAN = os.path.normpath(os.path.join(HERE, ".."))
CLAIM = os.environ.get("PMART_CLAIM", "http://192.168.0.34:8204/api/v1")
ES = os.environ.get("PMART_ES_SEARCH", "https://192.168.0.222:9200")
FIELDS = ("version", "state", "refundState", "type", "orderId", "returnDeadlineAt")


def source_claims():
    out, after, pages = {}, None, 0
    while True:
        q = {"size": 500}
        if after:
            q["after"] = after
        req = urllib.request.Request(CLAIM + "/internal/claim-search-exports?" + urllib.parse.urlencode(q),
                                     headers={"X-Source-System": "pc1-ops"})
        page = json.load(urllib.request.urlopen(req, timeout=60))
        pages += 1
        for it in page.get("items", []):
            out[it["claimId"]] = it
        after = page.get("nextCursor")
        if not after:
            return out, pages


def es_claims():
    pw = open(os.path.join(LAN, ".secrets", "es-search-rag-orders-password"), encoding="utf-8").read().strip()
    h = {"Authorization": "Basic " + base64.b64encode(f"pmart-rag-orders:{pw}".encode()).decode(),
         "Content-Type": "application/json"}
    ctx = ssl.create_default_context(cafile=os.path.join(LAN, "tls", "pmart-lan-root-ca.crt"))
    out, after = {}, None
    while True:
        body = {"size": 1000, "sort": [{"claimId": "asc"}], "query": {"match_all": {}},
                "_source": ["claimId", "linked", "visibility", *FIELDS]}
        if after:
            body["search_after"] = after
        r = json.load(urllib.request.urlopen(urllib.request.Request(ES + "/claim-search/_search",
                                                                     json.dumps(body).encode(), h), context=ctx, timeout=60))
        hits = r["hits"]["hits"]
        for x in hits:
            out[x["_source"]["claimId"]] = x["_source"]
        if len(hits) < 1000:
            return out
        after = hits[-1]["sort"]


def main():
    out_dir = sys.argv[1]
    os.makedirs(out_dir, exist_ok=True)
    src, pages = source_claims()
    es = es_claims()
    findings, pending, by_vis = [], [], {}
    for cid, s in src.items():
        d = es.get(cid)
        if d is None:
            findings.append({"claimId": cid, "class": "ES_DOCUMENT_MISSING"})
            continue
        for f in FIELDS:
            if s.get(f) != d.get(f) and not (f == "version" and d.get(f) is not None and int(d[f]) > int(s.get(f) or -1)):
                findings.append({"claimId": cid, "class": "ES_VALUE_OR_VERSION_MISMATCH", "field": f,
                                 "source": s.get(f), "search": d.get(f)})
        vis = d.get("visibility")
        by_vis[vis] = by_vis.get(vis, 0) + 1
        if vis == "PENDING_LINK":
            pending.append(cid)
    for cid in es:
        if cid not in src:
            findings.append({"claimId": cid, "class": "ES_UNEXPECTED_OR_STALE"})
    summary = {"at": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "sourceClaims": len(src), "sourcePages": pages,
               "esDocs": len(es), "byVisibility": by_vis, "pendingLink": {"count": len(pending), "ids": pending[:20],
                                                                           "meaning": "주문 사본이 아직 없어 고객에게 안 보임(문제 아님)"},
               "findings": len(findings), "byClass": {}}
    for x in findings:
        k = x["class"] + (":" + x["field"] if "field" in x else "")
        summary["byClass"][k] = summary["byClass"].get(k, 0) + 1
    json.dump(findings, open(os.path.join(out_dir, "findings.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    json.dump(summary, open(os.path.join(out_dir, "summary.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print(json.dumps(summary, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
