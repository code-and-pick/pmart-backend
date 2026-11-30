"""재색인 뒤 의미 검색 칸 옮기기(2026-12-01 — products-v11 → v12 때 처음).

전체 재생(REINDEX.md §2)은 Kafka 사건으로 문서를 다시 만든다. 그런데 의미 검색 칸(aiTags·semanticVector·semanticHash·
semanticModel·semanticAtMs — ADR-0088)은 사건이 아니라 search-service 뒤 작업(SemanticEnricher, 2분마다 4개)이 쓴다. 그대로
별칭을 바꾸면 새 색인에 벡터가 없어 몇 시간 동안 의미 검색이 약해진다. 그래서 별칭 교체(switch) 전에 옛 색인의 그 칸만 새 색인으로
부분 갱신(update, doc)한다 — 다시 만들지 않는다. 새 색인에 없는 상품은 건너뛴다(만들지 않음).

    python -I deploy/lan/elastic/semantic-copy.py <옛 색인> <새 색인> [--apply]

--apply 없이는 셀 뿐이다. 계정은 search-service(products* 읽기·쓰기), 비밀번호는 .secrets 파일에서 — 화면에 내지 않는다.
"""

import base64
import json
import os
import ssl
import sys
import urllib.request

FIELDS = ["aiTags", "semanticVector", "semanticHash", "semanticModel", "semanticAtMs"]


def main() -> None:
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    apply = "--apply" in sys.argv
    if len(args) != 2:
        print(__doc__)
        sys.exit(2)
    old, new = args
    lan = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    ctx = ssl.create_default_context(cafile=os.path.join(lan, "tls", "pmart-lan-root-ca.crt"))
    with open(os.path.join(lan, ".secrets", "es-search-search-service-password"), encoding="utf-8") as f:
        pw = f.read().strip()
    auth = "Basic " + base64.b64encode(f"pmart-search-service:{pw}".encode()).decode()
    es = os.environ.get("PMART_SEARCH_ES", "https://192.168.0.222:9200")

    def call(path, body=None, ndjson=False):
        data = None
        if body is not None:
            data = (body if ndjson else json.dumps(body)).encode()
        req = urllib.request.Request(
            es + path,
            data=data,
            method="GET" if body is None else "POST",
            headers={
                "Authorization": auth,
                "Content-Type": "application/x-ndjson" if ndjson else "application/json",
            },
        )
        with urllib.request.urlopen(req, context=ctx, timeout=60) as r:
            return json.load(r)

    have = set()
    after = None
    while True:
        body = {"size": 500, "_source": False, "sort": [{"productId": "asc"}], "query": {"match_all": {}}}
        if after:
            body["search_after"] = after
        hits = call(f"/{new}/_search", body)["hits"]["hits"]
        if not hits:
            break
        have.update(h["_id"] for h in hits)
        after = hits[-1]["sort"]
    todo = []
    after = None
    while True:
        body = {
            "size": 200,
            "_source": FIELDS,
            "sort": [{"productId": "asc"}],
            "query": {"exists": {"field": "semanticHash"}},
        }
        if after:
            body["search_after"] = after
        hits = call(f"/{old}/_search", body)["hits"]["hits"]
        if not hits:
            break
        for h in hits:
            if h["_id"] in have:
                todo.append((h["_id"], {k: h["_source"][k] for k in FIELDS if k in h["_source"]}))
        after = hits[-1]["sort"]
    print(f"{old} 의미 칸 있는 문서 중 {new} 에 있는 것 {len(todo)}건 (새 색인 문서 {len(have)}건)")
    if not apply:
        print("셀 뿐 — 옮기려면 --apply")
        return
    done = failed = 0
    for i in range(0, len(todo), 100):
        lines = []
        for _id, doc in todo[i : i + 100]:
            lines.append(json.dumps({"update": {"_index": new, "_id": _id}}))
            lines.append(json.dumps({"doc": doc}))
        r = call("/_bulk", "\n".join(lines) + "\n", ndjson=True)
        for it in r["items"]:
            if it["update"].get("status", 500) < 300:
                done += 1
            else:
                failed += 1
    print(f"옮김 {done}건, 실패 {failed}건")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
