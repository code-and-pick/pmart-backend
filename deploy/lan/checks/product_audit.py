"""상품 전체 원천 전수 대조(지시서 v2 2026-11-30 20:51 §8 — 2026-12-01 사용자 "그냥 이순서로 다해줘"). 읽기만 한다.

원천(소유 서비스 API — 온라인 검색 경로가 아닌 운영 대조 도구):
  product-service  GET /products(커서 끝까지)·/products/{id}(SKU·카테고리·버전)·/categories/tree
  product-content  GET /product-contents?productIds=&include=search(이름·설명·원산지·영양·알레르기·원재료·이미지)
  pricing          GET /prices?skus=(대표 SKU 기본가·가격 버전)
  mfc-inventory    GET /internal/availability-exports(센터×SKU 취급, 커서 끝까지)
검색 데이터: 검색 ES products 별칭 전체(운영 읽기 계정).
임베딩: 원천 값으로 search-service SemanticRules.hash(이름\\n카테고리 경로\\n설명 앞 400자\\n임베딩 모델\\n꼬리표 모델\\np2)를 다시 계산해
semanticHash 와 비교, 벡터 차원·유한·0 벡터·모델 이름.

분류(§8.3): ES_DOCUMENT_MISSING · ES_FIELD_MISSING · ES_VALUE_OR_VERSION_MISMATCH · ES_UNEXPECTED_OR_STALE · SOURCE_DATA_GAP ·
INTENTIONALLY_EXCLUDED · VECTOR_MISSING · VECTOR_INVALID · VECTOR_STALE · VERIFICATION_UNAVAILABLE.

  python -I deploy/lan/checks/product_audit.py <출력 폴더>
결과: <출력>/audit.json(상품별), <출력>/summary.json(분류별 수). 토큰·비밀번호는 출력하지 않는다.
"""
import base64
import hashlib
import json
import math
import os
import ssl
import sys
import time
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import staff_auth  # noqa: E402

LAN = os.path.dirname(HERE)
GW = staff_auth.GW
CONTENT = os.environ.get("PMART_CONTENT", "http://192.168.0.34:8102/api/v1")
# 상품 상세는 게이트웨이 요청 제한을 피해 product-service 로 직접(같은 직원 토큰 검증)
PRODUCT = os.environ.get("PMART_PRODUCT", "http://192.168.0.34:8101/api/v1")
ES = os.environ.get("PMART_SEARCH_ES", "https://192.168.0.222:9200")
CENTERS = ["MFC-BJG-01", "MFC-BNG-01", "MFC-CHC-01", "MFC-MOKPO-01", "MFC-SEJ-01"]
EMBED_MODEL = os.environ.get("PMART_EMBED_MODEL", "qwen3-embedding:0.6b")  # search-service-lan.yml semantic.embedding-model
TAG_MODEL = os.environ.get("PMART_TAG_MODEL", "qwen3:4b")  # semantic.tag-model
PROMPT_VERSION = "p2"  # SemanticRules.PROMPT_VERSION
DIMS = 1024
CTX = ssl.create_default_context(cafile=os.path.join(LAN, "tls", "pmart-lan-root-ca.crt"))


def get(url, headers=None, retries=6):
    for i in range(retries):
        try:
            req = urllib.request.Request(url, headers=headers or {})
            with urllib.request.urlopen(req, timeout=30, context=CTX if url.startswith("https") else None) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            if e.code == 429 and i < retries - 1:  # 게이트웨이 요청 제한 — 기다렸다 다시
                time.sleep(int(e.headers.get("Retry-After") or 0) or 2 ** i)
                continue
            if e.code < 500 or i == retries - 1:
                raise
        except OSError:
            if i == retries - 1:
                raise
        time.sleep(1 + i)


def es_all():
    with open(os.path.join(LAN, ".secrets", "es-search-ops-read-password"), encoding="utf-8") as f:
        pw = f.read().strip()
    h = {"Authorization": "Basic " + base64.b64encode(f"pmart-ops-read:{pw}".encode()).decode(),
         "Content-Type": "application/json"}
    out, after = {}, None
    while True:
        body = {"size": 200, "sort": [{"productId": "asc"}], "query": {"match_all": {}}}
        if after:
            body["search_after"] = after
        req = urllib.request.Request(ES + "/products/_search", data=json.dumps(body).encode(), headers=h, method="POST")
        with urllib.request.urlopen(req, timeout=60, context=CTX) as r:
            hits = json.load(r)["hits"]["hits"]
        if not hits:
            return out
        for x in hits:
            out[x["_id"]] = x["_source"]
        after = hits[-1]["sort"]


def es_discounts():
    """검색 ES sku-discounts 사본 — 지금 걸린(끝 전·할인액 > 0) SKU → 문서."""
    with open(os.path.join(LAN, ".secrets", "es-search-ops-read-password"), encoding="utf-8") as f:
        pw = f.read().strip()
    h = {"Authorization": "Basic " + base64.b64encode(f"pmart-ops-read:{pw}".encode()).decode(),
         "Content-Type": "application/json"}
    body = {"size": 5000, "query": {"range": {"unitDiscount": {"gt": 0}}}}
    req = urllib.request.Request(ES + "/sku-discounts/_search", data=json.dumps(body).encode(), headers=h, method="POST")
    with urllib.request.urlopen(req, timeout=60, context=CTX) as r:
        now = int(time.time() * 1000)
        return {x["_source"]["sku"]: x["_source"] for x in json.load(r)["hits"]["hits"]
                if not isinstance(x["_source"].get("endsAtMs"), (int, float)) or x["_source"]["endsAtMs"] > now}


def semantic_hash(name, path, description):
    d = " ".join((description or "").split())
    d = d[:400]
    text = f"{name}\n{'>'.join(path)}\n{d}\n{EMBED_MODEL}\n{TAG_MODEL}\n{PROMPT_VERSION}"
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    out_dir = sys.argv[1]
    os.makedirs(out_dir, exist_ok=True)
    token, _ = staff_auth.staff_token("seed-md")
    H = {"Authorization": "Bearer " + token}
    started = time.strftime("%Y-%m-%dT%H:%M:%S%z")

    # 1. 원천 상품 전체(커서 끝까지)
    products, cursor, pages = [], None, 0
    while True:
        q = {"size": 200}
        if cursor:
            q["cursor"] = cursor
        page = get(GW + "/products?" + urllib.parse.urlencode(q), H)
        products += page["items"]
        pages += 1
        cursor = (page.get("page") or {}).get("nextCursor")
        if not cursor:
            break
    ids = [p["productId"] for p in products]
    dup = len(ids) - len(set(ids))
    detail = {}
    for pid in ids:
        detail[pid] = get(PRODUCT + f"/products/{pid}", H)
    tree = get(GW + "/categories/tree")
    paths = {}
    for n in tree.get("nodes", []):
        paths[n["categoryId"]] = [x.strip() for x in (n.get("path") or "").split(">") if x.strip()]

    # 2. 콘텐츠(게시본) — 100개씩
    cards = {}
    for i in range(0, len(ids), 100):
        r = get(CONTENT + "/product-contents?" + urllib.parse.urlencode(
            {"productIds": ",".join(ids[i:i + 100]), "include": "search"}))
        for c in r.get("items", []):
            cards[c["productId"]] = c

    # 3. 가격(대표 SKU)
    rep = {pid: ((detail[pid].get("skus") or [{}])[0].get("sku")) for pid in ids}
    skus = sorted({s for s in rep.values() if s})
    prices, not_set = {}, set()
    for i in range(0, len(skus), 100):
        r = get(GW + "/prices?" + urllib.parse.urlencode({"skus": ",".join(skus[i:i + 100])}))
        for p in r.get("items", []):
            prices[p["sku"]] = p
        not_set.update(r.get("notSet", []))

    # 4. 센터 취급(센터마다 커서 끝까지)
    # 센터 취급: mfc-inventory 소유 내보내기 GET /internal/availability-exports(센터×SKU handlingEnabled — IV-11, 판매 가능 발행기가
    # 계산한 값). 화면용 /mfcs/{센터}/sku-handlings 는 센터 직원 범위라 시험 계정으로 403
    INV = os.environ.get("PMART_INVENTORY", "http://192.168.0.222:8301/api/v1")
    handling = {}  # sku -> set(center) where enabled
    handling_rows = 0
    for c in CENTERS:
        cur = None
        while True:
            q = {"mfcId": c, "size": 500}
            if cur:
                q["after"] = cur
            r = get(INV + "/internal/availability-exports?" + urllib.parse.urlencode(q))
            for it in r.get("items", []):
                handling_rows += 1
                if it.get("handlingEnabled"):
                    handling.setdefault(it["sku"], set()).add(c)
            cur = r.get("nextCursor")
            if not cur:
                break

    # 4-1. 할인 — promotion 소유 조회(지금 걸린 가장 큰 기간 할인, 단가 = 대표 SKU 기본가)
    PROMO = os.environ.get("PMART_PROMOTION", "http://192.168.0.34:8109/api/v1")
    discounts = {}
    priced = [(s_, prices[s_]["basePrice"]) for s_ in skus if s_ in prices and prices[s_].get("basePrice") is not None]
    for i in range(0, len(priced), 500):
        body = json.dumps({"items": [{"sku": a, "unitPrice": b} for a, b in priced[i:i + 500]]}).encode()
        req = urllib.request.Request(PROMO + "/internal/price-discounts", data=body, method="POST", headers={
            "Content-Type": "application/json", "X-Source-System": "pmart-audit", "Idempotency-Key": os.urandom(8).hex()})
        with urllib.request.urlopen(req, timeout=60) as r:
            for it in json.load(r).get("items", []):
                if (it.get("unitDiscount") or 0) > 0:
                    discounts[it["sku"]] = it

    # 5. ES
    es = es_all()
    es_disc = es_discounts()

    results = []
    for pid in ids:
        d, card, doc = detail[pid], cards.get(pid), es.get(pid)
        sku = rep[pid]
        findings = []

        def f(cls, field, source=None, search=None):
            findings.append({"class": cls, "field": field,
                             "source": source if not isinstance(source, set) else sorted(source),
                             "search": search})

        if doc is None:
            f("ES_DOCUMENT_MISSING", "_doc")
        else:
            def eq(field, src, es_val=None, cls="ES_VALUE_OR_VERSION_MISMATCH"):
                v = doc.get(field) if es_val is None else es_val
                if src is None and v is None:
                    return
                if v is None:
                    f("ES_FIELD_MISSING", field, src, None)
                elif src != v:
                    f(cls, field, src, v)

            eq("productVersion", d.get("version"))
            eq("saleState", d.get("saleState"))
            eq("primaryCategoryId", d.get("primaryCategoryId"))
            if sorted(d.get("categoryIds") or []) != sorted(doc.get("categoryIds") or []):
                f("ES_VALUE_OR_VERSION_MISMATCH", "categoryIds", d.get("categoryIds"), doc.get("categoryIds"))
            eq("representativeSku", sku)
            if card is None:
                if doc.get("name"):
                    f("ES_UNEXPECTED_OR_STALE", "name", None, doc.get("name"))
                else:
                    f("INTENTIONALLY_EXCLUDED", "content", "게시 콘텐츠 없음 — 검색 질의가 name 있는 문서만", None)
            else:
                sf = card.get("search") or {}
                eq("name", card.get("name"))
                eq("contentVersion", card.get("contentVersion"))
                eq("description", sf.get("description"))
                eq("originType", sf.get("originType"))
                eq("originText", sf.get("originText"))
                img = (card.get("mainImage") or {}).get("url") if isinstance(card.get("mainImage"), dict) else None
                eq("imageUrl", img)
                eq("nutrition", card.get("nutrition") if isinstance(card.get("nutrition"), dict) else None)
                eq("allergens", card.get("allergens") if isinstance(card.get("allergens"), dict) else None)
                if (sf.get("ingredients") or []) != (doc.get("ingredients") or []):
                    f("ES_FIELD_MISSING" if not doc.get("ingredients") else "ES_VALUE_OR_VERSION_MISMATCH",
                      "ingredients", sf.get("ingredients"), doc.get("ingredients"))
            # 가격
            if sku in not_set or sku not in prices:
                f("SOURCE_DATA_GAP", "basePrice", f"pricing 에 {sku} 가격 없음", doc.get("basePrice"))
                if doc.get("basePrice") is not None:
                    f("ES_UNEXPECTED_OR_STALE", "basePrice", None, doc.get("basePrice"))
            else:
                p = prices[sku]
                eq("basePrice", p.get("basePrice"))
                eq("priceVersion", p.get("priceVersion") or p.get("version"))
            # 할인(지금 걸린 것 — 할인가·할인율)
            src_d, es_d = discounts.get(sku), es_disc.get(sku)
            if src_d and not es_d:
                f("ES_DOCUMENT_MISSING", "sku-discounts", src_d.get("discountedUnitPrice"), None)
            elif es_d and not src_d:
                f("ES_UNEXPECTED_OR_STALE", "sku-discounts", None, es_d.get("salePrice"))
            elif src_d and es_d and (src_d.get("discountedUnitPrice") != es_d.get("salePrice")
                                     or src_d.get("ratePercent") != es_d.get("ratePercent")):
                f("ES_VALUE_OR_VERSION_MISMATCH", "sku-discounts",
                  [src_d.get("discountedUnitPrice"), src_d.get("ratePercent")], [es_d.get("salePrice"), es_d.get("ratePercent")])
            # 취급
            want = sorted(handling.get(sku, set()))
            got = sorted(doc.get("carriedMfcIds") or [])
            if not want and sku not in {s for s in handling}:
                if not got:
                    f("SOURCE_DATA_GAP", "carriedMfcIds", f"취급 켠 센터 없음({sku})", got)
            if want != got:
                f("ES_VALUE_OR_VERSION_MISMATCH", "carriedMfcIds", want, got)
            # 임베딩(검색 대상 — 이름이 있는 문서)
            if card is not None:
                vec = doc.get("semanticVector")
                if vec is None:
                    f("VECTOR_MISSING", "semanticVector")
                elif (len(vec) != DIMS or any((not isinstance(x, (int, float))) or math.isnan(x) or math.isinf(x)
                                               for x in vec) or all(x == 0 for x in vec)):
                    f("VECTOR_INVALID", "semanticVector", f"차원 {DIMS}·유한·0 아님", f"차원 {len(vec)}")
                else:
                    path = paths.get(d.get("primaryCategoryId") or "", [])
                    if not path and d.get("primaryCategoryId"):
                        # 대표 카테고리가 지금 발효 트리에 없다 — 원천(product) 공백. 뒤 작업도 빈 경로로 벡터를 만든다(해시는 빈 경로로 비교)
                        f("SOURCE_DATA_GAP", "primaryCategoryId", f"발효 트리에 {d.get('primaryCategoryId')} 없음", None)
                    want_h = semantic_hash(card.get("name") or "", path, (card.get("search") or {}).get("description"))
                    if doc.get("semanticHash") != want_h:
                        f("VECTOR_STALE", "semanticHash", want_h[:12], (doc.get("semanticHash") or "")[:12])
                    want_m = f"{EMBED_MODEL}+{TAG_MODEL}"  # SemanticEnricher: 임베딩 모델 + "+" + 꼬리표 모델
                    if doc.get("semanticModel") != want_m:
                        f("VECTOR_STALE", "semanticModel", want_m, doc.get("semanticModel"))
        results.append({"productId": pid, "saleState": d.get("saleState"), "sku": sku,
                        "name": (card or {}).get("name") or d.get("internalName"), "findings": findings})
    extra = sorted(set(es) - set(ids))
    for pid in extra:
        results.append({"productId": pid, "findings": [{"class": "ES_UNEXPECTED_OR_STALE", "field": "_doc",
                                                         "source": "원천 상품 목록에 없음", "search": None}]})

    summary = {
        "startedAt": started,
        "source": {"products": len(ids), "pages": pages, "duplicateIds": dup, "published": len(cards),
                   "representativeSkus": len(skus), "pricesSet": len(prices), "pricesNotSet": len(not_set),
                   "handlingRows": handling_rows, "categoryNodes": len(paths), "activeDiscounts": len(discounts)},
        "search": {"esDocs": len(es), "esOnly": len(extra)},
        "models": {"embedding": EMBED_MODEL, "tag": TAG_MODEL, "prompt": PROMPT_VERSION, "dims": DIMS},
        "byClass": {}, "byClassField": {}, "productsClean": 0,
    }
    for r in results:
        if not r["findings"]:
            summary["productsClean"] += 1
        for x in r["findings"]:
            summary["byClass"][x["class"]] = summary["byClass"].get(x["class"], 0) + 1
            k = f'{x["class"]}:{x["field"]}'
            summary["byClassField"][k] = summary["byClassField"].get(k, 0) + 1
    with open(os.path.join(out_dir, "audit.json"), "w", encoding="utf-8") as fo:
        json.dump(results, fo, ensure_ascii=False, indent=1)
    with open(os.path.join(out_dir, "summary.json"), "w", encoding="utf-8") as fo:
        json.dump(summary, fo, ensure_ascii=False, indent=1)
    print(json.dumps(summary, ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
