"""AI 꼬리표 근거 검증(2026-12-01 지시서 0559 §5 — 작업 B). 읽기만: 태그·벡터를 바꾸지 않고 모델도 부르지 않는다.

    python -X utf8 deploy/lan/checks/tag_audit.py <결과 폴더>

- 대상: products 의 모든 상품(태그 0개 포함). 근거 = 같은 문서의 상품명·카테고리 경로(발효 트리)·설명·원재료·원산지 글(작업 C 에서 원천과
  같음을 확인한 사본) + 승인된 동의어(search-synonym-rules state).
- aiTags 는 공백으로 이은 문자열이라 원래 태그 경계를 알 수 없다 → 공백으로 나눈 낱말 단위로 판정하고 boundaryKnown=false 로 남긴다.
- 판정(재현 가능한 규칙만, LLM 판정 없음):
  SUPPORTED          낱말(또는 승인 동의어)이 근거 글에 있다 / 근거 글의 낱말이 그 낱말을 품는다(예: 근거 "국물라면" ⊃ "국물")
  TAG_CONTRADICTED   근거와 반대: 보관 방식(이름·근거에 냉동인데 냉장 등), 알코올 없음 상품의 주종 꼬리표, 가전 이름(냉장고 등)을 식품에
  TAG_UNSUPPORTED    정책 금지 표현(SemanticRules BANNED + 인증 성격 낱말) — 구조화 원천을 대신하지 못한다
  TAG_REVIEW_REQUIRED 위에 안 걸리는 나머지(상황·용도·맛 추론 등) — 사람 검토 목록
- 태그-벡터 정합성: semanticHash 에 태그가 없어 지금 벡터가 지금 태그로 만들어졌는지 증명할 수 없다 → VERIFICATION_UNAVAILABLE(모든 태그 상품).
"""

import base64
import json
import os
import re
import ssl
import sys
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
LAN = os.path.dirname(HERE)
sys.path.insert(0, HERE)
import staff_auth  # noqa: E402

ES = os.environ.get("PMART_SEARCH_ES", "https://192.168.0.222:9200")
BANNED = ["국산", "국내산", "수입", "원산지", "유기농", "무농약", "최저가", "알레르기", "함유", "무첨가", "건강", "다이어트", "직사광선",
          "고온", "보관", "주의", "금지"]  # SemanticRules.BANNED 와 같게
CERT_LIKE = ["친환경", "무항생제", "동물복지", "HACCP", "해썹", "인증", "저탄소"]  # 인증·표시 성격 — 구조화 원천 필드가 정본
APPLIANCES = ["냉장고", "냉동고", "김치냉장고", "세탁기", "청소기"]
ALCOHOL_TAGS = ["술", "주류", "과실주", "리큐르", "소주", "맥주", "와인", "막걸리", "청주", "위스키", "하이볼"]
STORAGE = {"냉동": "FROZEN", "냉장": "CHILLED", "상온": "AMBIENT", "실온": "AMBIENT"}


def es_call(index, body):
    pw = open(os.path.join(LAN, ".secrets", "es-search-ops-read-password"), encoding="utf-8").read().strip()
    h = {"Authorization": "Basic " + base64.b64encode(f"pmart-ops-read:{pw}".encode()).decode(), "Content-Type": "application/json"}
    ctx = ssl.create_default_context(cafile=os.path.join(LAN, "tls", "pmart-lan-root-ca.crt"))
    with urllib.request.urlopen(urllib.request.Request(f"{ES}/{index}/_search", data=json.dumps(body).encode(), headers=h), context=ctx, timeout=60) as r:
        return json.load(r)


def norm(s):
    return re.sub(r"\s+", "", (s or "")).lower()


def main():
    out_dir = sys.argv[1]
    os.makedirs(out_dir, exist_ok=True)
    fields = ["productId", "name", "description", "ingredients", "originText", "primaryCategoryId", "aiTags", "semanticHash", "semanticModel", "semanticAtMs", "contentVersion", "saleState"]
    docs, after = [], None
    while True:
        body = {"size": 500, "sort": [{"productId": "asc"}], "_source": fields, "query": {"match_all": {}}}
        if after:
            body["search_after"] = after
        hits = es_call("products", body)["hits"]["hits"]
        docs += [x["_source"] for x in hits]
        if len(hits) < 500:
            break
        after = hits[-1]["sort"]
    tree = json.load(urllib.request.urlopen(staff_auth.GW + "/categories/tree", timeout=30))
    paths = {n["categoryId"]: [x.strip() for x in (n.get("path") or "").split(">") if x.strip()] for n in tree.get("nodes", [])}
    syn_state = [x["_source"] for x in es_call("search-synonym-rules", {"size": 50, "query": {"term": {"kind": "state"}}})["hits"]["hits"]]
    synonyms = {}
    for st in syn_state:
        for rule in st.get("rules", []):
            terms = [norm(t) for t in rule.get("terms", [])]
            for t in terms:
                synonyms.setdefault(t, set()).update(terms)

    results, review = [], []
    counts = {"products": len(docs), "withTags": 0, "zeroTags": 0, "tokens": 0, "SUPPORTED": 0, "TAG_CONTRADICTED": 0,
              "TAG_UNSUPPORTED": 0, "TAG_REVIEW_REQUIRED": 0, "vectorTagProofUnavailable": 0}
    for d in docs:
        tags = (d.get("aiTags") or "").split()
        if not tags:
            counts["zeroTags"] += 1
            results.append({"productId": d["productId"], "name": d.get("name"), "tags": [], "status": "NO_TAGS"})
            continue
        counts["withTags"] += 1
        counts["vectorTagProofUnavailable"] += 1
        path = paths.get(d.get("primaryCategoryId") or "", [])
        ing = " ".join(d.get("ingredients") or []) if isinstance(d.get("ingredients"), list) else str(d.get("ingredients") or "")
        evidence = {"name": d.get("name") or "", "category": " ".join(path), "description": d.get("description") or "",
                    "ingredients": ing, "origin": d.get("originText") or ""}
        ev_norm = {k: norm(v) for k, v in evidence.items()}
        all_ev = "".join(ev_norm.values())
        name_n = ev_norm["name"]
        alcohol_free = any(w in name_n for w in ("무알콜", "무알코올", "논알콜", "0.0", "제로"))
        storage_src = {v for k, v in STORAGE.items() if k in name_n or k in ev_norm["description"]}
        per = []
        for t in tags:
            counts["tokens"] += 1
            tn = norm(t)
            status, reason = None, None
            if any(b in t for b in BANNED):
                status, reason = "TAG_UNSUPPORTED", "정책 금지 표현(BANNED) — 구조화 원천이 정본"
            elif any(c.lower() in tn for c in CERT_LIKE) and not any(tn in v for v in ev_norm.values()):
                status, reason = "TAG_UNSUPPORTED", "인증·표시 성격인데 근거 글에 없음(다른 표시에서 추론) — 구조화 원천이 정본"
            elif tn in [norm(a) for a in APPLIANCES]:
                status, reason = "TAG_CONTRADICTED", "가전 이름 — 식품·생활용품 상품의 종류·쓰임이 아님"
            elif alcohol_free and any(tn == norm(a) for a in ALCOHOL_TAGS):
                status, reason = "TAG_CONTRADICTED", "알코올 없는 상품에 주종 꼬리표"
            elif tn in STORAGE and storage_src and STORAGE[tn] not in storage_src:
                status, reason = "TAG_CONTRADICTED", f"보관 방식이 근거({'/'.join(sorted(storage_src))})와 다름"
            else:
                hit = next((k for k, v in ev_norm.items() if tn and tn in v), None)
                if not hit:
                    for s_ in synonyms.get(tn, ()):  # 승인 동의어
                        hit = next((k for k, v in ev_norm.items() if s_ in v), None)
                        if hit:
                            hit = f"{hit}(동의어 {s_})"
                            break
                if hit:
                    status, reason = "SUPPORTED", f"근거: {hit}"
                else:
                    status, reason = "TAG_REVIEW_REQUIRED", "근거 글에 없음 — 상황·용도·맛 추론인지 사람 검토"
            counts[status] += 1
            per.append({"tag": t, "status": status, "reason": reason})
            if status != "SUPPORTED":
                review.append({"productId": d["productId"], "name": d.get("name"), "category": " > ".join(path), "tag": t, "status": status, "reason": reason})
        results.append({"productId": d["productId"], "name": d.get("name"), "contentVersion": d.get("contentVersion"),
                        "semanticModel": d.get("semanticModel"), "boundaryKnown": False, "tags": per,
                        "vectorTagMatch": "VERIFICATION_UNAVAILABLE(semanticHash 에 태그 없음 — 지금 벡터의 입력 태그를 증명 못 함)"})
    summary = {"counts": counts, "synonymRules": sum(len(s.get("rules", [])) for s in syn_state), "categoryNodes": len(paths),
               "notes": ["aiTags 는 공백으로 이은 문자열 — 원래 태그 경계 모름(낱말 단위 판정)",
                         "SUPPORTED 는 근거 글에 그 낱말이 있다는 뜻 — 문맥상 맞는지(부정 표현 등)까지는 보장하지 않는다",
                         "태그-벡터 정합성은 전부 VERIFICATION_UNAVAILABLE — 입력 해시(태그 포함)를 저장하기 전까지"]}
    with open(os.path.join(out_dir, "tags.json"), "w", encoding="utf-8") as fo:
        json.dump(results, fo, ensure_ascii=False, indent=1)
    with open(os.path.join(out_dir, "review.json"), "w", encoding="utf-8") as fo:
        json.dump(review, fo, ensure_ascii=False, indent=1)
    with open(os.path.join(out_dir, "summary.json"), "w", encoding="utf-8") as fo:
        json.dump(summary, fo, ensure_ascii=False, indent=1)
    print(json.dumps(summary, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
