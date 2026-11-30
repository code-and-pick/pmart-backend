"""검색 동의어 규칙 하나 넣기·고치기(ADR-0073 SEARCH_SYNONYM 승인 흐름) — 2026-12-01 계란 묶음(사용자 "(가-2)"·"(b)").

seed-md(MD) 변경 요청·제출 → seed-approver(운영 관리자) 승인 → search-service 가 승인 사건으로 반영(동의어 집합·규칙 색인).
기준 버전은 GET /search/synonym-rules 의 version. 같은 규칙·같은 낱말이면 건너뛴다.

  python -I deploy/lan/seed/search_synonym.py seed-egg 계란 달걀 대란 특란 왕란            # 계획만
  python -I deploy/lan/seed/search_synonym.py seed-egg 계란 달걀 대란 특란 왕란 --apply    # 요청·승인
"""
import json
import os
import sys
import time
import uuid

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "checks"))
import staff_auth  # noqa: E402

GW = staff_auth.GW


def call(method, path, token, body=None, version=None):
    h = {"Authorization": "Bearer " + token}
    if method != "GET":
        h.update({"Idempotency-Key": str(uuid.uuid4()), "X-Source-System": "pmart-seed"})
    if version is not None:
        h["X-Expected-Version"] = str(version)
    return staff_auth._json(method, GW + path, body, h)


def rules(token):
    st, cur = call("GET", "/search/synonym-rules", token)
    if st != 200:
        raise SystemExit(f"지금 규칙 조회 실패 HTTP {st} {cur}")
    return cur


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    apply = "--apply" in sys.argv
    if len(args) < 3:
        raise SystemExit(__doc__)
    rule_id, terms = args[0], args[1:]
    md, _ = staff_auth.staff_token("seed-md")
    cur = rules(md)
    before = next((r for r in cur.get("rules", []) if r.get("ruleId") == rule_id), None)
    print(f"지금 규칙 버전 {cur.get('version')}, {rule_id}: {before['terms'] if before else '(없음)'} → {terms}")
    if before and before.get("terms") == terms:
        print("같음 → 건너뜀")
        return
    if not apply:
        print("계획만 — --apply 로 요청·승인")
        return
    approver, _ = staff_auth.staff_token("seed-approver")
    attrs = {"op": "UPSERT", "terms": terms}
    if before:
        attrs["before"] = before["terms"]
    body = {
        "type": "SEARCH_SYNONYM",
        "targetService": "search-service",
        "targetRef": "pmart-product-synonyms",
        "targetExpectedVersion": cur.get("version"),
        "allowedActions": ["APPLY_SYNONYM_RULES"],
        "summary": f"검색 동의어 {rule_id}: {', '.join(terms)}",
        "lines": [{"lineKey": rule_id, "attributes": attrs}],
    }
    st, cr = call("POST", "/change-requests", md, body)
    if st != 201:
        raise SystemExit(f"변경 요청 실패 HTTP {st} {cr}")
    st, sub = call("POST", f"/change-requests/{cr['changeRequestId']}/submissions", md, None, cr["version"])
    if st not in (200, 202):
        raise SystemExit(f"제출 실패 HTTP {st} {sub}")
    st, dec = call("POST", f"/approvals/{sub['resultId']}/decisions", approver,
                   {"decision": "APPROVE", "comment": f"검색 동의어 {rule_id}(pmart-seed)"})
    if st not in (200, 201, 202):
        raise SystemExit(f"승인 실패 HTTP {st} {dec}")
    print(f"승인 {sub['resultId']}")
    for _ in range(30):
        now = rules(md)
        got = next((r for r in now.get("rules", []) if r.get("ruleId") == rule_id), None)
        if got and got.get("terms") == terms:
            print(f"반영: 버전 {now.get('version')} {rule_id} = {got['terms']}")
            return
        time.sleep(2)
    raise SystemExit("60초 안에 반영 안 됨 — 승인 반영 회신(search-service) 확인")


if __name__ == "__main__":
    main()
