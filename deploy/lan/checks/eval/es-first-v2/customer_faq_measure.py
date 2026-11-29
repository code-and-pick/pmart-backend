#!/usr/bin/env python3
"""고객에게 문장을 생성하지 않고 FAQ 원문을 답으로 보여 주면 얼마나 맞나(2026-11-29). 코드·LAN 설정 변경 없음.

평가셋의 고객 질문을 rag-query 내부 경로로 묻고, 돌려준 근거 3개 가운데 FAQ 가 몇 위에 있는지와 그 본문을 적는다. 맞는지 판정은 사람이 한다.
사용: python customer_faq_measure.py <출력 json>   (저장소 루트에서)
"""
import collections
import json
import sys
import uuid
import urllib.request

RAG = "http://192.168.0.34:8517/api/v1/internal/rag-searches"
ES = "http://192.168.0.222:9200/rag-customer/_search"


def post(url, body, headers=None):
    h = {"Content-Type": "application/json"}
    h.update(headers or {})
    with urllib.request.urlopen(urllib.request.Request(url, data=json.dumps(body).encode(), headers=h), timeout=90) as r:
        return json.load(r)


def main(out_path):
    questions = json.load(open("deploy/lan/checks/eval/es-first-v2/questions.json", encoding="utf-8"))["questions"]
    rows = []
    for q in [x for x in questions if x["role"] == "customer"]:
        d = post(RAG, {"scope": "CUSTOMER", "question": q["q"]},
                 {"Idempotency-Key": str(uuid.uuid4()), "X-Source-System": "faq-measure"})
        cards = []
        for e in d["evidence"]:
            src = post(ES, {"size": 1, "_source": ["content"], "query": {"term": {"chunkId": e["chunkId"]}}})["hits"]["hits"][0]["_source"]
            cards.append({"type": e.get("documentType"), "document": e["documentId"], "heading": e.get("heading"), "content": src["content"]})
        faq_rank = next((i + 1 for i, c in enumerate(cards) if c["type"] == "FAQ"), None)
        rows.append({"id": q["id"], "split": q["split"], "label": q["label"], "q": q["q"], "expected": q.get("answer"),
                     "exit": d["exit"], "faqRank": faq_rank, "cards": cards})
    json.dump(rows, open(out_path, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print("고객 질문", len(rows), "· 끝난 곳", dict(collections.Counter(r["exit"] for r in rows)),
          "· FAQ 순위", dict(collections.Counter(str(r["faqRank"]) for r in rows)))
    for r in rows:
        print(f"\n{r['id']} {r['label']} {r['exit']} FAQ={r['faqRank']} | {r['q']}\n  기대: {r['expected']}")
        if r["faqRank"]:
            c = r["cards"][r["faqRank"] - 1]
            print(f"  FAQ[{r['faqRank']}] {c['heading']} :: {c['content'][:170]}".replace("\n", " ").replace("  FAQ", "\n  FAQ", 0))


if __name__ == "__main__":
    main(sys.argv[1])
