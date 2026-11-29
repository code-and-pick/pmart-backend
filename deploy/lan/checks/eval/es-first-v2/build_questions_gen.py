#!/usr/bin/env python3
"""③ 답 생성 확인용 새 질문 30개(2026-11-29, 기존 평가셋이 쓰지 않은 문서 위주) → questions-gen.json 과 검토표.

정답 근거(excerpt)가 문서(pmart-all-docs, 아래 COMMIT)에 글자 그대로 있는지 확인한다. 질문·정답은 PC 1 세션이 만들었고 **사용자 검토 전**이다.
사용(저장소 루트): python build_questions_gen.py <pmart-all-docs 경로> <검토표.md>
"""
import json
import subprocess
import sys

COMMIT = "173f851"
O, C = "operator/", "customer/"
CA, FQ = C + "customer_app/", C + "faq/"

# (id, role, label, 예/아니요, 질문, 정답, 문서, 근거 문장)
Q = [
    ("N01", "operator", "GROUNDED", True, "행사를 만든 마케팅 담당자가 자기 행사를 직접 승인해도 되나요?", "아니요 — 요청한 사람은 승인할 수 없음", O + "backoffice/03-approval", "변경을 요청한 사람은 그 요청을 승인할 수 없습니다"),
    ("N02", "operator", "GROUNDED", True, "재고 조정을 승인한 사람이 그 조정을 직접 실행할 수 있어요?", "아니요 — 승인한 사람은 직접 실행할 수 없음", O + "backoffice/03-approval", "승인한 사람이 직접 실행할 수 없습니다"),
    ("N03", "operator", "GROUNDED", True, "승인이 나면 직원이 반영 버튼을 따로 눌러야 하나요?", "아니요 — 업무 시스템이 자동 반영", O + "backoffice/03-approval", "승인 뒤에 직원이 따로 반영 버튼을 누르지 않습니다"),
    ("N04", "operator", "GROUNDED", True, "인사 관리자가 본인 권한을 신청할 수 있나요?", "아니요", O + "backoffice/02-roles-permissions", "인사 관리자는 자기 권한을 요청할 수 없습니다"),
    ("N05", "operator", "GROUNDED", True, "운영 관리자가 고객 문의에 답변해도 되나요?", "아니요 — 볼 수는 있지만 답하지 않음", O + "backoffice/05-customer-center-cases", "운영 관리자는 고객 문의를 볼 수 있지만 답하지 않습니다"),
    ("N06", "operator", "GROUNDED", True, "닫힌 고객 문의를 다시 열 수 있어요?", "아니요 — 새 문의로 받음", O + "backoffice/05-customer-center-cases", "닫힌 문의는 다시 열지 않습니다"),
    ("N07", "operator", "GROUNDED", True, "상담원별 만족도 점수를 확인할 수 있나요?", "아니요 — 상담원별 숫자는 보여 주지 않음", O + "backoffice/05-customer-center-cases", "상담원별 숫자는 보여 주지 않습니다"),
    ("N08", "operator", "GROUNDED", True, "포장이 끝나면 배차가 자동으로 시작되나요?", "아니요 — 센터 점원이 배차를 요청해야 시작", O + "delivery/03-dispatch", "배차 요청이 없으면 배차하지 않습니다"),
    ("N09", "operator", "GROUNDED", False, "라이더 위치가 얼마나 최근이어야 배차 대상이 되나요?", "최근 2분 안", O + "delivery/03-dispatch", "최근 2분 안에 위치가 들어온 라이더"),
    ("N10", "operator", "GROUNDED", True, "고객센터에서 결제한 주문의 일부 상품만 취소해 줄 수 있나요?", "아니요 — 주문 전체 취소만", O + "order_claim/03-cancel", "고객 앱과 고객센터 모두 주문 전체 취소만 받습니다"),
    ("N11", "operator", "GROUNDED", True, "환불 금액은 지금 판매가로 다시 계산하나요?", "아니요 — 주문 당시 단가와 금액", O + "order_claim/05-refund", "지금 가격으로 다시 계산하지 않습니다"),
    ("N12", "operator", "GROUNDED", True, "일부 환불로 상품액이 3만원 아래가 되면 배달팁을 다시 받아요?", "아니요", O + "order_claim/05-refund", "배달팁을 새로 받거나 다시 결제하게 하지 않습니다"),
    ("N13", "operator", "GROUNDED", True, "결품 환불한 상품을 나중에 찾으면 원래 주문에 넣어 보내나요?", "아니요 — 원하면 새 주문", O + "mfc/04-picking-packing", "그 주문에 다시 넣어 보내지 않습니다"),
    ("N14", "operator", "GROUNDED", False, "배차 요청할 때 출하 준비 예상 시간은 몇 분까지 넣을 수 있어요?", "1분에서 180분", O + "mfc/04-picking-packing", "1분에서 180분 사이로 입력합니다"),
    ("N15", "operator", "GROUNDED", False, "전달 실패를 잘못 확정했으면 언제까지 되돌릴 수 있나요?", "확정 뒤 30분 안", O + "delivery/04-pickup-completion-failure", "확정 뒤 30분 안에 되돌릴 수 있습니다"),
    ("N16", "operator", "NO_GROUNDING", False, "직원 구내식당은 몇 시까지 운영하나요?", None, None, None),
    ("N17", "operator", "NO_GROUNDING", False, "라이더에게 지급하는 유니폼은 몇 벌인가요?", None, None, None),
    ("N18", "operator", "GROUNDED", True, "취소 접수가 라이더 인계보다 빨랐으면 무조건 취소되나요?", "아니요 — 센터가 먼저 확정한 결과가 유효", O + "order_claim/03-cancel", "접수 시각만으로 라이더 인계보다 먼저라고 보지 않습니다"),
    ("N19", "customer", "GROUNDED", True, "상품 준비 들어갔는데 지금 취소돼요?", "아니요 — 준비 시작 뒤에는 취소 불가, 받은 뒤 반품", CA + "08-order-cancel", "상품 준비가 시작된 뒤에는 앱과 고객센터 모두에서 주문을 취소할 수 없습니다"),
    ("N20", "customer", "GROUNDED", False, "단순 변심으로 반품하면 돈을 얼마 내야 해요?", "회수비 9,000원", CA + "13-return-exchange", "회수비 9,000원을 회원이 부담합니다"),
    ("N21", "customer", "GROUNDED", True, "아직 배달 중인데 미리 반품 신청해도 되나요?", "아니요 — 받은 뒤에만", CA + "13-return-exchange", "반품은 상품을 받은 뒤에만 신청할 수 있습니다"),
    ("N22", "customer", "GROUNDED", True, "결제했는데 배송지 바꿀 수 있어요?", "아니요", CA + "07-delivery-area-address", "결제 뒤에는 주소, 연락처, 요청 사항을 바꿀 수 없습니다"),
    ("N23", "customer", "GROUNDED", False, "얼마 이상 사야 주문이 되나요?", "15,000원", FQ + "11-payment-fees", "**15,000원**이에요"),
    ("N24", "customer", "GROUNDED", False, "배달비 안 내려면 얼마 사야 돼요?", "30,000원 이상(또는 첫 주문)", FQ + "11-payment-fees", "**30,000원 이상**이거나 **첫 주문**이면 배달팁이 **무료**예요"),
    ("N25", "customer", "GROUNDED", True, "쿠폰 두 장 같이 쓸 수 있나요?", "아니요 — 주문 한 건에 한 장", FQ + "11-payment-fees", "**주문 한 건에 한 장**만 쓸 수 있어요"),
    ("N26", "customer", "GROUNDED", True, "맥주도 주문할 수 있어요?", "아니요 — 주류 미지원", FQ + "13-alcohol", "아직 주류 구매는 지원하지 않아요"),
    ("N27", "customer", "GROUNDED", True, "일부 취소하면 봉투값도 돌려주나요?", "아니요 — 전체 취소만", CA + "14-refund", "결품 등으로 일부만 취소된 경우에는 환불하지 않습니다"),
    ("N28", "customer", "GROUNDED", True, "무거워서 두 번에 나눠 오면 배달비 더 내요?", "아니요", CA + "06-order-payment-fees", "배달팁을 더 받지 않습니다"),
    ("N29", "customer", "NO_GROUNDING", False, "매주 자동으로 보내 주는 정기배송도 있나요?", None, None, None),
    ("N30", "customer", "NO_GROUNDING", False, "해외에서 발급한 카드로 결제하면 수수료가 붙나요?", None, None, None),
]
# 근거 없음 질문은 이 낱말이 그 범위 문서에 없는지만 확인한다(전수 판단은 사람이)
ABSENT = {"N16": "구내식당", "N17": "유니폼", "N29": "정기배송", "N30": "해외"}


def main(docs, review):
    def git(*args):
        return subprocess.run(["git", "-C", docs, *args], capture_output=True, text=True, encoding="utf-8")

    out, problems = [], []
    for qid, role, label, yesno, q, answer, doc, excerpt in Q:
        if doc:
            text = git("show", f"{COMMIT}:{doc}.md").stdout
            if excerpt not in text:
                problems.append(f"{qid}: 근거 문장 없음 {doc}")
        else:
            hit = git("grep", "-l", ABSENT[qid], COMMIT, "--", role).stdout.split()
            if hit:
                problems.append(f"{qid}: '{ABSENT[qid]}' 가 문서에 있음 {hit[:3]}")
        out.append({"id": qid, "group": qid, "role": role, "type": "YESNO" if yesno else "VALUE", "q": q, "label": label,
                    "answer": answer, "evidence": [{"doc": doc + ".md", "excerpt": excerpt}] if doc else [],
                    "commit": COMMIT, "split": "gen", "reviewed": False})
    for p in problems:
        print(p)
    if problems:
        sys.exit(1)
    path = "deploy/lan/checks/eval/es-first-v2/questions-gen.json"
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        json.dump({"_comment": "③ 답 생성 확인용(2026-11-29). build_questions_gen.py 로 만든다. 사용자 검토 전.", "questions": out},
                  f, ensure_ascii=False, indent=1)
    lines = ["# 답 생성 확인용 새 질문 30개 — 검토표 (2026-11-29)", "",
             f"PC 1 세션이 만든 것. 문서 판 `{COMMIT}`. **맞지 않는 정답·어색한 질문을 알려 주세요.**", "",
             "| 번호 | 대상 | 질문 | 기대 답 | 근거 문장 |", "|---|---|---|---|---|"]
    for r in out:
        who = "직원" if r["role"] == "operator" else "고객"
        ev = r["evidence"][0]["excerpt"].replace("**", "") if r["evidence"] else "(문서에 없음 — 답하지 않아야 함)"
        lines.append(f"| {r['id']} | {who} | {r['q']} | {r['answer'] or '답 없음'} | {ev} |")
    with open(review, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")
    print(f"{len(out)}문항 · 직원 {sum(r['role'] == 'operator' for r in out)} · 고객 {sum(r['role'] == 'customer' for r in out)}"
          f" · 예/아니요 {sum(r['type'] == 'YESNO' for r in out)} · 근거 없음 {sum(r['label'] == 'NO_GROUNDING' for r in out)}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
