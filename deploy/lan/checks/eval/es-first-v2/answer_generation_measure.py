#!/usr/bin/env python3
"""③ 답 생성 측정 — 옛 RAG 의 지시문·응답 형식(format json, think false, usedIds·grounded)을 새 RAG 근거에 붙여 평가셋으로 잰다(2026-11-29).

LAN 설정은 바꾸지 않는다: 검색은 rag-query 내부 경로(생성 꺼진 상태), 청크 본문은 ES, 생성은 ollama 를 직접 부른다.
지시문은 옛 서비스 소스(GenerativeAnswerGenerator.SYSTEM)에서 읽는다 — 옛 인용 검사(CitationVerifier)·재시도·발췌 대체는 재지 않는다.
대신 단순 검사 하나: 답의 숫자가 인용한 근거에 모두 있는가(numbersOk).

사용: python answer_generation_measure.py <출력 json>   (저장소 루트에서)
"""
import json
import re
import sys
import time
import uuid
import urllib.request

RAG = "http://192.168.0.34:8517/api/v1/internal/rag-searches"
ES = "http://192.168.0.222:9200"
OLLAMA = "http://192.168.0.34:11434/api/chat"
SCOPE = {"operator": ("OPERATOR", "rag-operator"), "customer": ("CUSTOMER", "rag-customer")}


def old_system(service, package):
    src = open(f"services/{service}/src/main/java/com/pmart/{package}/application/GenerativeAnswerGenerator.java",
               encoding="utf-8").read()
    block = re.search(r'static final String SYSTEM =\s*"""\n(.*?)\n\s*""";', src, re.S).group(1)
    lines = block.split("\n")
    indent = min(len(x) - len(x.lstrip()) for x in lines if x.strip())
    return "\n".join(x[indent:] for x in lines) + "\n"


def post(url, body, headers=None, timeout=120):
    h = {"Content-Type": "application/json"}
    h.update(headers or {})
    req = urllib.request.Request(url, data=json.dumps(body).encode(), headers=h)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.load(r)


def main(out_path):
    system = {"operator": old_system("ai-assistant-service", "assistant"),
              "customer": old_system("customer-assistant-service", "customerassistant")}
    questions = json.load(open("deploy/lan/checks/eval/es-first-v2/questions.json", encoding="utf-8"))["questions"]
    rows = []
    for q in questions:
        scope, alias = SCOPE[q["role"]]
        r = post(RAG, {"scope": scope, "question": q["q"]},
                 {"Idempotency-Key": str(uuid.uuid4()), "X-Source-System": "answer-measure"})
        row = {k: q[k] for k in ("id", "split", "role", "label", "q")}
        row.update(expected=q.get("answer"), exit=r["exit"])
        if r["exit"] == "HYBRID":
            texts = []
            for e in r["evidence"]:
                hit = post(f"{ES}/{alias}/_search", {"size": 1, "_source": ["sectionPath", "content"],
                                                     "query": {"term": {"chunkId": e["chunkId"]}}})["hits"]["hits"][0]["_source"]
                texts.append(hit["sectionPath"] + "\n" + hit["content"])
            user = "".join(f'<doc id="D{i + 1}">\n{t.replace("</doc", "<" + chr(92) + "/doc")}\n</doc>\n' for i, t in enumerate(texts))
            user += "\n질문: " + q["q"]
            t0 = time.time()
            d = post(OLLAMA, {"model": "qwen3:4b", "stream": False, "think": False, "format": "json", "keep_alive": "24h",
                              "options": {"temperature": 0.2, "num_ctx": 8192},
                              "messages": [{"role": "system", "content": system[q["role"]]}, {"role": "user", "content": user}]})
            row["seconds"] = round(time.time() - t0, 2)
            row["tokens"] = d.get("eval_count")
            raw = d.get("message", {}).get("content", "")
            try:
                j = json.loads(raw)
                row["answer"], row["used"], row["grounded"] = str(j["answer"]), list(j.get("usedIds", [])), bool(j.get("grounded", True))
            except (ValueError, KeyError, TypeError):
                row["parseError"] = raw[:200]
            if "answer" in row:
                cited = " ".join(texts[int(u[1:]) - 1] for u in row["used"] if re.fullmatch(r"D[1-9]", str(u)) and int(u[1:]) <= len(texts))
                nums = re.findall(r"\d+(?:[.,]\d+)*", row["answer"])
                row["citedOk"] = bool(cited)
                row["numbersOk"] = all(n in cited for n in nums)
            row["evidence"] = texts
        rows.append(row)
        print(q["id"], row["exit"], row.get("seconds", ""), flush=True)
    json.dump(rows, open(out_path, "w", encoding="utf-8"), ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main(sys.argv[1])
