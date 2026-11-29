#!/usr/bin/env python3
"""③ 답 생성 측정 2 — rag-query-service 의 실제 응답(검사 포함)을 평가셋 62문항으로 받는다. 판정은 사람이 한다.

사용: python answer_generation_service.py <서비스 주소, 예 http://localhost:18517> <출력 json>   (저장소 루트에서)
"""
import json
import statistics
import sys
import time
import uuid
import urllib.request


def main(base, out_path):
    questions = json.load(open("deploy/lan/checks/eval/es-first-v2/questions.json", encoding="utf-8"))["questions"]
    rows = []
    for q in questions:
        body = {"scope": "OPERATOR" if q["role"] == "operator" else "CUSTOMER", "question": q["q"]}
        req = urllib.request.Request(base + "/api/v1/internal/rag-searches", data=json.dumps(body).encode(),
                                     headers={"Content-Type": "application/json", "Idempotency-Key": str(uuid.uuid4()),
                                              "X-Source-System": "answer-measure"})
        t = time.time()
        with urllib.request.urlopen(req, timeout=90) as r:
            d = json.load(r)
        row = {k: q[k] for k in ("id", "split", "role", "label", "q")}
        row.update(expected=q.get("answer"), exit=d["exit"], answer=d.get("answer"), seconds=round(time.time() - t, 2),
                   generateMs=(d.get("millis") or {}).get("generate"))
        rows.append(row)
    json.dump(rows, open(out_path, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    for role in ("operator", "customer"):
        h = [r for r in rows if r["role"] == role and r["exit"] == "HYBRID"]
        g = sorted(r["generateMs"] for r in h if r["generateMs"] is not None)
        extra = f" · 생성 {len(g)}건 중앙 {statistics.median(g)}ms 최대 {g[-1]}ms" if g else " · 생성 0건"
        print(f"{role}: HYBRID {len(h)} · 답 {sum(r['answer'] is not None for r in h)}{extra}")
    print("HYBRID 밖에서 답이 나온 것:", sum(r["answer"] is not None for r in rows if r["exit"] != "HYBRID"))
    for r in rows:
        if r["role"] == "operator" and r["exit"] == "HYBRID":
            print(f"\n{r['id']} {r['label']} | {r['q']}\n  기대: {r['expected']}\n  답: {r['answer']}")


if __name__ == "__main__":
    main(sys.argv[1].rstrip("/"), sys.argv[2])
