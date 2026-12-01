"""products.skuIds 한 번 채우기(2026-12-01 지시서 1011 C-4).

Logstash 가 상품 사건(ProductVersionPublished)의 skus 전부를 skuIds 로 넣게 바뀌었지만, 이미 색인된 상품은 다음 사건까지 비어 있다.
소유 서비스(product-service 상세)의 SKU 목록으로 비어 있는 문서만 채운다(이미 있으면 그대로 — Logstash 가 쓴 값을 덮지 않음).
대표 SKU 는 바꾸지 않는다.

    python -X utf8 deploy/lan/checks/backfill_sku_ids.py            # 바꿀 것만 센다
    python -X utf8 deploy/lan/checks/backfill_sku_ids.py --apply    # 쓴다(logstash 계정)
"""

import base64
import importlib.util
import json
import os
import ssl
import sys
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("product_audit", os.path.join(HERE, "product_audit.py"))
pa = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pa)

LAN = os.path.normpath(os.path.join(HERE, ".."))
ES = "https://192.168.0.222:9200"


def es_request(user, secret, path, body):
    pw = open(os.path.join(LAN, ".secrets", secret), encoding="utf-8").read().strip()
    ctx = ssl.create_default_context(cafile=os.path.join(LAN, "tls", "pmart-lan-root-ca.crt"))
    h = {"Authorization": "Basic " + base64.b64encode(f"{user}:{pw}".encode()).decode()}
    data = body if isinstance(body, bytes) else json.dumps(body).encode()
    h["Content-Type"] = "application/x-ndjson" if isinstance(body, bytes) else "application/json"
    with urllib.request.urlopen(urllib.request.Request(ES + path, data=data, headers=h), context=ctx, timeout=120) as r:
        return json.load(r)


def main():
    apply = "--apply" in sys.argv
    token, _ = pa.staff_auth.staff_token("seed-md")
    H = {"Authorization": "Bearer " + token}
    ids, cursor = [], None
    while True:
        q = {"size": 200}
        if cursor:
            q["cursor"] = cursor
        page = pa.get(pa.GW + "/products?" + urllib.parse.urlencode(q), H)
        ids += [p["productId"] for p in page["items"]]
        cursor = (page.get("page") or {}).get("nextCursor")
        if not cursor:
            break
    want = {}
    for pid in ids:
        skus = [x.get("sku") for x in (pa.get(pa.PRODUCT + f"/products/{pid}", H).get("skus") or []) if x.get("sku")]
        if skus:
            want[pid] = skus
    hits, _ = pa.es_paged("products", [{"productId": "asc"}], {"bool": {"must_not": [{"exists": {"field": "skuIds"}}]}},
                          source=["productId"])
    missing = [h["_source"]["productId"] for h in hits if h["_source"].get("productId") in want]
    no_source = [h["_source"].get("productId") for h in hits if h["_source"].get("productId") not in want]
    print(json.dumps({"sourceProducts": len(ids), "withSkus": len(want), "esMissingSkuIds": len(hits),
                      "toFill": len(missing), "esWithoutSource": no_source[:10],
                      "multiSku": sum(1 for v in want.values() if len(v) > 1)}, ensure_ascii=False))
    if not apply or not missing:
        return
    lines = []
    for pid in missing:
        lines.append(json.dumps({"update": {"_index": "products", "_id": pid}}))
        lines.append(json.dumps({"script": {"lang": "painless",
                                            "source": "if (ctx._source.skuIds == null) { ctx._source.skuIds = params.s } else { ctx.op = 'noop' }",
                                            "params": {"s": want[pid]}}}, ensure_ascii=False))
    res = es_request("pmart-logstash-search", "es-search-logstash-password", "/_bulk?refresh=true",
                     ("\n".join(lines) + "\n").encode("utf-8"))
    results = [list(i.values())[0].get("result") for i in res["items"]]
    print(json.dumps({"errors": res["errors"], "updated": results.count("updated"), "noop": results.count("noop")}))


if __name__ == "__main__":
    main()
