#!/usr/bin/env python3
"""직원 답 생성 — Qwen3 생각 단계(think) 끄기/켜기 비교(2026-11-30, 사용자 "켜고 싶은데" → "순서대로 해줘").

지금 rag-query 와 똑같이 부른다: 지시문은 rag-query OllamaAnswer.SYSTEM(저장소 소스에서 읽음), 근거는 rag-query 내부 경로의 evidence
(sectionPath + 본문, D1~D3), format json, qwen3:4b, 온도 0.2, 문맥 8192. 답 검사도 서비스와 같다(근거 없음·인용 없음·근거에 없는 숫자·
질문 되풀이 → 답 없음). LAN 설정은 바꾸지 않는다(ollama 를 직접 부른다). 직원(operator) 질문 중 HYBRID 만 — 서비스가 답을 만드는 곳.
질문마다 끄기 → 켜기 한 번씩. 25초를 넘기면 서비스에서는 답 없음(근거만)이 된다(timeout25 로 표시).

사용(저장소 루트): python -I deploy/lan/checks/eval/es-first-v2/think_compare.py <출력 json>
"""
import json
import re
import sys
import time
import uuid
import urllib.request

RAG = "http://192.168.0.40:8517/api/v1/internal/rag-searches"  # 2026-11-30 pc4
OLLAMA = "http://192.168.0.34:11434/api/chat"  # pc2
SRC = "services/rag-query-service/src/main/java/com/pmart/ragquery/infrastructure/OllamaAnswer.java"


def system_prompt():
    src = open(SRC, encoding="utf-8").read()
    block = re.search(r'static final String SYSTEM =\s*"""\n(.*?)\n\s*""";', src, re.S).group(1)
    lines = block.split("\n")
    indent = min(len(x) - len(x.lstrip()) for x in lines if x.strip())
    return "\n".join(x[indent:] for x in lines) + "\n"


def post(url, body, headers=None, timeout=180):
    h = {"Content-Type": "application/json; charset=utf-8"}
    h.update(headers or {})
    req = urllib.request.Request(url, data=json.dumps(body, ensure_ascii=False).encode("utf-8"), headers=h)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.load(r)


def numbers(text):
    return set(re.findall(r"\d+(?:\.\d+)*", re.sub(r"(?<=\d),(?=\d{3})", "", text)))


def letters(text):
    return re.sub(r"[^\w]", "", text).replace("_", "")


def accept(question, out, passages):
    """서비스 OllamaAnswer.accept 와 같은 규칙. (답 또는 None, 사유)."""
    answer = str(out.get("answer", "")).strip()
    if not out.get("grounded", True) or not answer:
        return None, "근거 없음"
    cited = ""
    for u in out.get("usedIds", []) or []:
        m = re.fullmatch(r"D([1-9])", str(u))
        if m and int(m.group(1)) <= len(passages):
            cited += passages[int(m.group(1)) - 1] + "\n"
    if not cited:
        return None, "인용 없음"
    if not numbers(answer) <= numbers(cited):
        return None, "근거에 없는 숫자"
    if answer.endswith("?") or letters(answer) == letters(question):
        return None, "질문 되풀이"
    return answer, "통과"


def generate(system, question, passages, think):
    user = "".join(f'<doc id="D{i + 1}">\n{p.replace("</doc", "<" + chr(92) + "/doc")}\n</doc>\n' for i, p in enumerate(passages))
    user += "\n질문: " + question
    t0 = time.time()
    d = post(OLLAMA, {"model": "qwen3:4b", "stream": False, "think": think, "format": "json", "keep_alive": "24h",
                      "options": {"temperature": 0.2, "num_ctx": 8192},
                      "messages": [{"role": "system", "content": system}, {"role": "user", "content": user}]})
    sec = round(time.time() - t0, 2)
    msg = d.get("message", {})
    content = msg.get("content", "")
    if "</think>" in content:
        content = content[content.rindex("</think>") + len("</think>"):].strip()
    r = {"seconds": sec, "timeout25": sec > 25, "evalTokens": d.get("eval_count"),
         "thinkingChars": len(msg.get("thinking") or "")}
    try:
        out = json.loads(content)
        r["answer"], r["reason"] = accept(question, out, passages)
        r["raw"] = str(out.get("answer", ""))[:300]
    except (ValueError, TypeError, AttributeError):
        r["answer"], r["reason"], r["raw"] = None, "JSON 해석 실패", content[:200]
    if r["timeout25"]:
        r["answer"], r["reason"] = None, "25초 초과(서비스는 근거만)"
    return r


def main(out_path):
    system = system_prompt()
    qs = [q for q in json.load(open("deploy/lan/checks/eval/es-first-v2/questions.json", encoding="utf-8"))["questions"]
          if q["role"] == "operator"]
    rows = []
    for q in qs:
        r = post(RAG, {"scope": "OPERATOR", "question": q["q"]},
                 {"Idempotency-Key": str(uuid.uuid4()), "X-Source-System": "think-compare"})
        row = {"id": q["id"], "label": q.get("label"), "q": q["q"], "expected": q.get("answer"), "exit": r["exit"]}
        if r["exit"] == "HYBRID":
            passages = [(e.get("sectionPath") or "") + "\n" + (e.get("content") or "") for e in r["evidence"]]
            row["off"] = generate(system, q["q"], passages, False)
            row["on"] = generate(system, q["q"], passages, True)
            print(q["id"], "off", row["off"]["seconds"], row["off"]["reason"], "| on", row["on"]["seconds"],
                  row["on"]["reason"], row["on"]["thinkingChars"], flush=True)
        rows.append(row)
    json.dump(rows, open(out_path, "w", encoding="utf-8"), ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main(sys.argv[1])
