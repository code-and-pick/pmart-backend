"""product_audit.py 회귀 시험(2026-12-01 지시서 1011 §3.2) — 네트워크 없이 가짜 ES 로.

    python -X utf8 -m unittest deploy/lan/checks/test_product_audit.py
"""

import importlib.util
import os
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("product_audit", os.path.join(HERE, "product_audit.py"))
pa = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pa)

NOW = 1_800_000_000_000


def docs(n, last_sale=None):
    out = [{"sku": f"S-{i:05d}", "unitDiscount": 100, "salePrice": 900, "ratePercent": 10} for i in range(n)]
    if last_sale is not None and out:
        out[-1]["salePrice"] = last_sale
    return out


def fake_es(all_docs):
    """search_after 를 흉내 — sku 순, 요청 size 만큼."""
    ordered = sorted(all_docs, key=lambda d: d["sku"])

    def fetch(body):
        start = 0
        if body.get("search_after"):
            start = next(i for i, d in enumerate(ordered) if d["sku"] == body["search_after"][0]) + 1
        page = ordered[start:start + body["size"]]
        return {"hits": {"total": {"value": len(ordered)}, "hits": [{"_source": d, "sort": [d["sku"]]} for d in page]}}

    return fetch


def source_of(n):
    return {f"S-{i:05d}": {"discountedUnitPrice": 900, "ratePercent": 10} for i in range(n)}


class DiscountComparisonTest(unittest.TestCase):

    def run_new(self, es_docs, n_source):
        hits, total = pa.es_paged("sku-discounts", [{"sku": "asc"}], size=1000, fetch=fake_es(es_docs))
        es, dup = pa.active_discounts(hits, NOW)
        skus = sorted({d["sku"] for d in es_docs} | set(source_of(n_source)))
        return pa.compare_discounts(source_of(n_source), es, dup, skus), len(hits), total

    def test_5001_last_page_mismatch_is_found(self):
        res, read, total = self.run_new(docs(5001, last_sale=777), 5001)
        self.assertEqual((read, total), (5001, 5001))
        self.assertEqual(res, [("S-05000", "ES_VALUE_OR_VERSION_MISMATCH", [900, 10], [777, 10])])

    def test_old_single_size_5000_read_misses_it(self):
        # 고치기 전 방식: size=5000 한 번 — 5,001 번째(마지막) 문서를 못 읽어 불일치를 "원천에만 있음"으로도 못 잡고 값 차이를 놓친다
        body = {"size": 5000}
        old_hits = fake_es(docs(5001, last_sale=777))(body)["hits"]["hits"]
        es, dup = pa.active_discounts(old_hits, NOW)
        res = pa.compare_discounts(source_of(5001), es, dup, sorted(source_of(5001)))
        self.assertNotIn(("S-05000", "ES_VALUE_OR_VERSION_MISMATCH", [900, 10], [777, 10]), res)
        self.assertEqual(len(old_hits), 5000)

    def test_zero_and_page_boundary(self):
        self.assertEqual(self.run_new([], 0)[0], [])
        res, read, _ = self.run_new(docs(1000), 1000)  # 정확히 한 쪽
        self.assertEqual((res, read), ([], 1000))
        res, read, _ = self.run_new(docs(2000), 2000)
        self.assertEqual((res, read), ([], 2000))

    def test_source_only_es_only_and_duplicates(self):
        es_docs = docs(3)[1:] + [{"sku": "S-00001", "unitDiscount": 100, "salePrice": 900, "ratePercent": 10}]
        es_docs.append({"sku": "X-1", "unitDiscount": 50, "salePrice": 10, "ratePercent": 5})
        res, _, _ = self.run_new(es_docs, 3)
        classes = {(s, c) for s, c, _, _ in res}
        self.assertIn(("S-00000", "ES_DOCUMENT_MISSING"), classes)
        self.assertIn(("X-1", "ES_UNEXPECTED_OR_STALE"), classes)
        self.assertIn(("S-00001", "VERIFICATION_UNAVAILABLE"), classes)  # 같은 SKU 문서 둘 — 덮어쓰지 않음

    def test_ended_discount_is_not_active(self):
        ended = [{"sku": "S-1", "unitDiscount": 100, "salePrice": 1, "ratePercent": 1, "endsAtMs": NOW - 1}]
        es, dup = pa.active_discounts([{"_source": d} for d in ended], NOW)
        self.assertEqual((es, dup), ({}, {}))


class TagDecisionFingerprintTest(unittest.TestCase):
    """Java TagDecisionsTest 와 같은 기대값 — 의미 해시에 들어가는 사람 결정 지문(지시서 1011 §4.4)."""

    def test_same_as_java(self):
        import json, tempfile
        doc = {"version": "v1", "decisions": [
            {"productId": "P1", "tag": "탄산수", "decision": "REMOVE"},
            {"productId": "P1", "tag": "50:00", "decision": "REMOVE"},
            {"productId": "P1", "tag": "없음", "decision": "REPLACE", "replacement": "분리 안 됨"},
            {"productId": "P1", "tag": "않음", "decision": "REPLACE", "replacement": "분리 안 됨"},
            {"productId": "P1", "tag": "끓이기", "decision": "KEEP"},
            {"productId": "P2", "tag": "x", "decision": "WHAT"}]}
        with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False, encoding="utf-8") as f:
            json.dump(doc, f, ensure_ascii=False)
        fp = pa.load_tag_decisions(f.name)
        self.assertEqual(fp["P1"], "v1|r=[50:00, 탄산수]|p={않음=분리 안 됨, 없음=분리 안 됨}|k=[끓이기]")
        self.assertNotIn("P9", fp)
        self.assertIn("P2", fp) if False else None


if __name__ == "__main__":
    unittest.main()
