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
import re
import ssl
import sys
import time
import urllib.error
import urllib.parse
import unicodedata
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
# 대상 센터는 center-master 정본(GET /centers)에서 — 상품 취급 대상 = 운영 중(ACTIVE) MFC. CDC 등은 제외 사유를 남긴다(2026-12-01 §3-2)
# 의도적으로 판매하지 않는 상품(사용자 결정) — 가격·취급 공백을 SOURCE_DATA_GAP 대신 INTENTIONALLY_EXCLUDED 로(근거 필수)
DECISIONS = {}


def load_decisions():
    """사용자 결정(의도적 미판매·판매 중지) — product_decisions.json(코드 상수 아님, 지시서 1011 §4.1)."""
    with open(os.path.join(HERE, "product_decisions.json"), encoding="utf-8") as fo:
        return {d["productId"]: d for d in json.load(fo)["decisions"]}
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


def active_discounts(hits, now_ms):
    """sku-discounts 문서(쪽을 끝까지 읽은 전부) → 지금 걸린 할인 SKU → 문서, 같은 SKU 가 둘 이상이면 중복 목록(덮어쓰지 않음).
    지금 걸림 = 할인액 > 0 이고 끝 시각이 없거나 지금 뒤(2026-12-01 지시서 1011 §3.2 — 옛 es_discounts 는 size=5000 한 번만 읽었다)."""
    out, dup = {}, {}
    for h in hits:
        src = h["_source"] if "_source" in h else h
        if not (src.get("unitDiscount") or 0) > 0:
            continue
        end = src.get("endsAtMs")
        if isinstance(end, (int, float)) and end <= now_ms:
            continue
        sku = src.get("sku")
        if sku in out:
            dup.setdefault(sku, [out[sku]]).append(src)
            continue
        out[sku] = src
    return out, dup


def compare_discounts(source, es, dup, skus):
    """SKU 마다 원천(promotion) 할인 ↔ ES 할인. (sku, 분류, 원천 값, ES 값) 목록."""
    res = []
    for sku in skus:
        if sku in dup:
            res.append((sku, "VERIFICATION_UNAVAILABLE", "ES 에 같은 SKU 할인 문서가 여럿", len(dup[sku])))
            continue
        a, b = source.get(sku), es.get(sku)
        if a and not b:
            res.append((sku, "ES_DOCUMENT_MISSING", a.get("discountedUnitPrice"), None))
        elif b and not a:
            res.append((sku, "ES_UNEXPECTED_OR_STALE", None, b.get("salePrice")))
        elif a and b and (a.get("discountedUnitPrice") != b.get("salePrice") or a.get("ratePercent") != b.get("ratePercent")):
            res.append((sku, "ES_VALUE_OR_VERSION_MISMATCH", [a.get("discountedUnitPrice"), a.get("ratePercent")],
                        [b.get("salePrice"), b.get("ratePercent")]))
    return res


_JAVA_WS = re.compile(r"[ \t\n\x0b\f\r]+")  # Java 정규식 \s(ASCII 공백만)


def _java_is_whitespace(ch):
    # Character.isWhitespace: 공백 구분자(줄 바꿈 안 되는 공백 \u00a0·\u2007·\u202f 는 아님) + \t\n\x0b\f\r\x1c-\x1f
    if ch in "\t\n\x0b\f\r\x1c\x1d\x1e\x1f":
        return True
    if ch in "\u00a0\u2007\u202f":
        return False
    return unicodedata.category(ch) in ("Zs", "Zl", "Zp")


def java_clip(d, limit=400):
    """SemanticRules.clip 과 같게(2026-12-01 지시서 §3-10): replaceAll("\\s+"," ").strip() 뒤 UTF-16 limit 단위로 자른다.
    잘린 자리가 서로게이트 쌍 가운데면 Java 는 짝 없는 서로게이트를 남기고 getBytes(UTF-8) 가 '?' 로 바꾼다."""
    t = _JAVA_WS.sub(" ", d or "")
    i, j = 0, len(t)
    while i < j and _java_is_whitespace(t[i]):
        i += 1
    while j > i and _java_is_whitespace(t[j - 1]):
        j -= 1
    t = t[i:j]
    units = t.encode("utf-16-le")
    if len(units) // 2 <= limit:
        return t
    cut = units[: limit * 2]
    last = int.from_bytes(cut[-2:], "little")
    if 0xD800 <= last <= 0xDBFF:  # 높은 서로게이트만 남음
        return cut[:-2].decode("utf-16-le") + "?"
    return cut.decode("utf-16-le")


TAG_DECISIONS_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "..",
                                  "services", "search-service", "src", "main", "resources", "semantic",
                                  "tag-decisions.json")


def load_tag_decisions(path=TAG_DECISIONS_FILE):
    """사람이 확정한 꼬리표(지시서 1011 §4.4) → 상품별 결정 지문 — Java TagDecisions.fingerprint 와 같은 글자."""
    try:
        doc = json.load(open(path, encoding="utf-8"))
    except (OSError, ValueError):
        return {}
    by = {}
    for d in doc.get("decisions", []):
        pid, tag = d.get("productId"), d.get("tag")
        if not pid or not tag:
            continue
        f = by.setdefault(pid, {"remove": [], "replace": {}, "keep": []})
        k = d.get("decision")
        if k == "REMOVE" and tag not in f["remove"]:
            f["remove"].append(tag)
        elif k == "REPLACE":
            f["replace"][tag] = d.get("replacement") or ""
        elif k == "KEEP":
            f["keep"].append(tag)
    ver = doc.get("version") or "unversioned"
    out = {}
    for pid, f in by.items():
        rm = "[" + ", ".join(sorted(f["remove"])) + "]"
        rp = "{" + ", ".join(f"{k}={v}" for k, v in sorted(f["replace"].items())) + "}"
        kp = "[" + ", ".join(f["keep"]) + "]"
        out[pid] = f"{ver}|r={rm}|p={rp}|k={kp}"
    return out


TAG_FP = load_tag_decisions()


def semantic_hash(name, path, description, product_id=None):
    d = java_clip(description)
    fp = TAG_FP.get(product_id) if product_id else None
    tag_model = TAG_MODEL + "#" + fp if fp else TAG_MODEL  # SemanticEnricher 와 같게(사람 결정이 있는 상품만)
    text = f"{name}\n{'>'.join(path)}\n{d}\n{EMBED_MODEL}\n{tag_model}\n{PROMPT_VERSION}"
    return hashlib.sha256(text.encode("utf-8", errors="replace")).hexdigest()


def es_paged(index, sort, query=None, source=True, size=1000, fetch=None):
    """색인 전체를 search_after 로 끝까지(2026-12-01 §3-5 — 고정 size 상한으로 잘리지 않게). 총수와 읽은 수를 같이 돌려준다."""
    h = ctx = None
    if fetch is None:
        pw = open(os.path.join(LAN, ".secrets", "es-search-ops-read-password"), encoding="utf-8").read().strip()
        h = {"Authorization": "Basic " + base64.b64encode(f"pmart-ops-read:{pw}".encode()).decode(),
             "Content-Type": "application/json"}
        ctx = ssl.create_default_context(cafile=os.path.join(LAN, "tls", "pmart-lan-root-ca.crt"))
    out, after, total = [], None, None
    while True:
        body = {"size": size, "sort": sort, "track_total_hits": True, "_source": source,
                "query": query or {"match_all": {}}}
        if after:
            body["search_after"] = after
        if fetch is not None:
            res = fetch(body)
        else:
            req = urllib.request.Request(f"{ES}/{index}/_search", data=json.dumps(body).encode(), headers=h)
            with urllib.request.urlopen(req, context=ctx, timeout=60) as r:
                res = json.load(r)
        total = res["hits"]["total"]["value"]
        hits = res["hits"]["hits"]
        out += hits
        if len(hits) < size:
            return out, total
        after = hits[-1]["sort"]


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    out_dir = sys.argv[1]
    os.makedirs(out_dir, exist_ok=True)
    global DECISIONS
    DECISIONS = load_decisions()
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

    # 2-1. 대상 센터(center-master 정본) — 운영 중 MFC 만 상품 취급 대상, 나머지는 제외 사유
    centers_all = get(GW + "/centers", H)
    centers_all = centers_all.get("items", centers_all) if isinstance(centers_all, dict) else centers_all
    CENTERS = sorted(c["centerId"] for c in centers_all if c.get("type") == "MFC" and c.get("state") == "ACTIVE")
    centers_excluded = {c["centerId"]: (f"{c.get('type')}·{c.get('state')} — 상품 취급(MFC 재고) 대상 아님"
                                        if c.get("type") != "MFC" else f"MFC {c.get('state')} — 운영 중 아님")
                        for c in centers_all if c["centerId"] not in CENTERS}

    # 3. 가격(전체 SKU — 대표 SKU 와 따로, 2026-12-01 §3-1). 대표 = 상세 skus[0](계약에 대표 표시 칸이 없다 — 정책 메모)
    allsku = {pid: [x.get("sku") for x in (detail[pid].get("skus") or []) if x.get("sku")] for pid in ids}
    rep = {pid: (allsku[pid][0] if allsku[pid] else None) for pid in ids}
    skus = sorted({x for v in allsku.values() for x in v})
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
    export = {}  # (center, sku) -> 내보내기 행(발행기가 마지막에 계산한 값 — 소유 서비스의 지금 설정 자체는 아님)
    for c in CENTERS:
        cur = None
        while True:
            q = {"mfcId": c, "size": 500}
            if cur:
                q["after"] = cur
            r = get(INV + "/internal/availability-exports?" + urllib.parse.urlencode(q))
            for it in r.get("items", []):
                handling_rows += 1
                export[(c, it["sku"])] = it
                if it.get("handlingEnabled"):
                    handling.setdefault(it["sku"], set()).add(c)
            cur = r.get("nextCursor")
            if not cur:
                break

    # 4-0. 지금 원천 값(C-3, mfc-inventory 0.55.0 availability-current-exports — 발행기와 같은 계산을 지금, 발행 없음)
    current, current_ok = {}, True
    handling_none = []  # 취급 설정 행 없음 = 꺼짐과 같은 뜻(사용자 결정 (가)) — 문제로 세지 않음
    for c in CENTERS:
        cur = None
        try:
            while True:
                q = {"mfcId": c, "size": 500}
                if cur:
                    q["after"] = cur
                r = get(INV + "/internal/availability-current-exports?" + urllib.parse.urlencode(q))
                for it in r.get("items", []):
                    current[(c, it["sku"])] = it
                cur = r.get("nextCursor")
                if not cur:
                    break
        except urllib.error.HTTPError as e:
            current_ok = False  # 아직 배포 전(404) 등 — 지금 원천 대조는 미검증으로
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
    disc_hits, disc_total = es_paged("sku-discounts", [{"sku": "asc"}], {"range": {"unitDiscount": {"gt": 0}}}, size=1000)
    disc_capped = disc_total > 5000  # 옛 고정 size=5000 이 잘랐을 수 있는가(이제 비교에는 쓰지 않음 — 참고용)
    es_disc, disc_dup = active_discounts(disc_hits, int(time.time() * 1000))
    # 전체 SKU 가격 — ES sku-prices 사본(끝까지)과 원천 pricing 을 SKU 마다(C-2)
    price_hits, price_total = es_paged("sku-prices", [{"sku": "asc"}], size=1000)
    es_price = {}
    price_dup = set()
    for h_ in price_hits:
        sp = h_["_source"]
        if sp.get("sku") in es_price:
            price_dup.add(sp.get("sku"))
        es_price[sp.get("sku")] = sp
    disc_findings = {}
    for sku_, cls_, a_, b_ in compare_discounts(discounts, es_disc, disc_dup, skus):
        disc_findings.setdefault(sku_, []).append((cls_, a_, b_))
    avail_hits, avail_total = es_paged("sku-availability", [{"mfcId": "asc"}, {"sku": "asc"}], size=1000)
    # 센터마다 _checkpoint 문서 하나(판매 가능 최신성 신호 — 상품 행 아님)는 따로 센다
    avail_checkpoints = sorted(h["_source"].get("mfcId") for h in avail_hits if h["_source"].get("sku") == "_checkpoint")
    es_avail = {(h["_source"].get("mfcId"), h["_source"].get("sku")): h["_source"] for h in avail_hits
                if h["_source"].get("sku") != "_checkpoint"}
    expected_pairs = {(c, x) for c in CENTERS for x in skus}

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
            # 가격 — 전체 SKU 를 sku-prices 사본과(값·판), 대표 SKU 는 위에서 products 요약 칸도 봤다(C-2)
            for x in allsku[pid]:
                fld = "sku-prices" if x == sku else "sku-prices(option)"
                src_p, es_p = prices.get(x), es_price.get(x)
                if x in price_dup:
                    f("VERIFICATION_UNAVAILABLE", fld, "ES 에 같은 SKU 가격 문서가 여럿", None)
                elif src_p and not es_p:
                    f("ES_DOCUMENT_MISSING", fld, src_p.get("basePrice"), None)
                elif es_p and not src_p:
                    f("ES_UNEXPECTED_OR_STALE", fld, None, es_p.get("price"))
                elif src_p and es_p and (src_p.get("basePrice") != es_p.get("price")
                                         or (src_p.get("priceVersion") or src_p.get("version")) != es_p.get("priceVersion")):
                    f("ES_VALUE_OR_VERSION_MISMATCH", fld, [src_p.get("basePrice"), src_p.get("priceVersion") or src_p.get("version")],
                      [es_p.get("price"), es_p.get("priceVersion")])
            # 할인 — 전체 SKU, 끝까지 읽은 ES 값으로(§3.2)
            for x in allsku[pid]:
                for cls_, a_, b_ in disc_findings.get(x, []):
                    f(cls_, "sku-discounts" if x == sku else "sku-discounts(option)", a_, b_)
            # 전체 SKU × 대상 센터: 발행(내보내기) ↔ ES 판매 가능 사본(2026-12-01 §6.3). 0·NULL·없음은 다른 상태
            for x in allsku[pid]:
                if x != sku:
                    if x in not_set or x not in prices:
                        f("SOURCE_DATA_GAP", "basePrice(option)", f"pricing 에 {x} 가격 없음", None)
                for c in CENTERS:
                    ex, ea = export.get((c, x)), es_avail.get((c, x))
                    # 지금 원천 ↔ 마지막 발행(C-3): 다르면 발행 누락·지연(색인 문제와 구분)
                    if current_ok:
                        cu = current.get((c, x))
                        if cu is None:
                            f("VERIFICATION_UNAVAILABLE", "availability.current", f"{c}:{x} 지금 값 내보내기에 없음(sku_projection 에 없음)", None)
                        else:
                            if cu.get("handlingRow") == "NONE":
                                # 2026-12-01 사용자 결정 (가): mfc-inventory 는 행 없음을 꺼짐으로 본다(끄기 요청도 changed=false — 행을 만들지 않음).
                                # 문제로 세지 않고 따로 센다
                                handling_none.append(f"{c}:{x}")
                            if ex is not None:
                                for k in ("handlingEnabled", "availableQty", "shippableAvailableQty"):
                                    if cu.get(k) != ex.get(k):
                                        f("PUBLISH_LAG_OR_MISSING", f"availability.{k}", f"{c}:{x} 지금={cu.get(k)!r}", ex.get(k))
                    if ex is None and ea is None:
                        f("VERIFICATION_UNAVAILABLE", "handling", f"{c}:{x} 내보내기·ES 둘 다 행 없음(설정 행 없음인지 발행 누락인지 내보내기로 구분 못 함)", None)
                    elif ea is None:
                        f("ES_DOCUMENT_MISSING", "sku-availability", f"{c}:{x}", None)
                    elif ex is None:
                        f("ES_UNEXPECTED_OR_STALE", "sku-availability", f"{c}:{x} 내보내기에 없음", ea.get("version"))
                    else:
                        for k in ("handlingEnabled", "availableQty", "shippableAvailableQty", "version"):
                            if ex.get(k) != ea.get(k):
                                f("ES_VALUE_OR_VERSION_MISMATCH", f"sku-availability.{k}", f"{c}:{x}={ex.get(k)!r}", ea.get(k))
            # 취급
            want = sorted({c for x in allsku[pid] for c in handling.get(x, set())})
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
                    want_h = semantic_hash(card.get("name") or "", path, (card.get("search") or {}).get("description"), pid)
                    if doc.get("semanticHash") != want_h:
                        f("VECTOR_STALE", "semanticHash", want_h[:12], (doc.get("semanticHash") or "")[:12])
                    want_m = f"{EMBED_MODEL}+{TAG_MODEL}"  # SemanticEnricher: 임베딩 모델 + "+" + 꼬리표 모델
                    if doc.get("semanticModel") != want_m:
                        f("VECTOR_STALE", "semanticModel", want_m, doc.get("semanticModel"))
        dec = DECISIONS.get(pid)
        if dec:
            stopped = d.get("saleState") == "SALE_STOPPED"
            if dec["kind"] == "SALE_STOP" and dec["state"] != "APPLIED":
                findings.append({"class": "PENDING_APPROVAL", "field": "saleState", "source": dec.get("approvalId"), "search": d.get("saleState"),
                                 "reason": dec["reason"]})
            elif dec["kind"] == "SALE_STOP" and not stopped:
                findings.append({"class": "ES_VALUE_OR_VERSION_MISMATCH", "field": "saleState(decision)", "source": "SALE_STOPPED(결정 반영됨)",
                                 "search": d.get("saleState"), "reason": "결정은 APPLIED 인데 원천 판매 상태가 판매 중지가 아님"})
            for x in findings:
                if x["class"] == "SOURCE_DATA_GAP" and x["field"] in dec.get("fields", []) and (dec["kind"] != "SALE_STOP" or stopped):
                    x["class"], x["reason"] = "INTENTIONALLY_EXCLUDED", f'{dec["reason"]} ({dec["source"]})'

        results.append({"productId": pid, "saleState": d.get("saleState"), "sku": sku, "skus": allsku[pid],
                        "name": (card or {}).get("name") or d.get("internalName"), "findings": findings})
    stale_avail = sorted(f"{c}:{x}" for (c, x) in es_avail if (c, x) not in expected_pairs)
    for key in stale_avail:  # 기대 집합 밖 ES 잔존 행도 문제로 센다(C-3 — 목록에만 두지 않음)
        results.append({"productId": None, "findings": [{"class": "ES_UNEXPECTED_OR_STALE", "field": "sku-availability",
                                                          "source": "기대 집합 밖", "search": key}]})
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
        "skus": {"total": len(skus), "singleSkuProducts": sum(1 for v in allsku.values() if len(v) == 1),
                 "multiSkuProducts": sum(1 for v in allsku.values() if len(v) > 1),
                 "noSkuProducts": sum(1 for v in allsku.values() if not v),
                 "representativePolicy": "상세 skus[0](product 계약에 대표 표시 칸 없음)"},
        "centers": {"target": CENTERS, "excluded": centers_excluded},
        "availabilityCurrent": {"available": current_ok, "rows": len(current),
                                "handlingRowNone": {"count": len(handling_none), "pairs": handling_none[:20],
                                                    "meaning": "행 없음 = 꺼짐(mfc-inventory 규칙, 2026-12-01 사용자 결정 (가))"},
                                "note": "지금 원천(mfc-inventory 계산) ↔ 마지막 발행 ↔ ES 3단계(C-3). available=false 면 0.55.0 배포 전 — 미검증"},
        "availability": {"expectedPairs": len(expected_pairs), "exportRows": len(export), "esRows": avail_total,
                         "esRowsRead": len(avail_hits), "esCheckpoints": avail_checkpoints, "esOnlyStale": stale_avail},
        "prices": {"esTotal": price_total, "esRead": len(price_hits), "esDuplicateSkus": len(price_dup), "sourceSet": len(prices),
                   "esOnly": sorted(set(es_price) - set(prices))},
        "discounts": {"esTotal": disc_total, "esRead": len(disc_hits), "esActive": len(es_disc), "esDuplicateSkus": len(disc_dup),
                      "sourceActive": len(discounts), "comparedSkus": len(skus), "oldFixedSize5000Capped": disc_capped},
        # 이 도구가 검사하지 않는 것 — PASS 로 세지 않는다(§3-6)
        "notVerified": {
            "rankingSignals": "작업 A — 리뷰·주문 원천 → storefront → ES 3층 대조 전",
            "aiTags": "작업 B — 태그 근거·태그↔벡터 입력 정합성 전(semanticHash 에 태그가 없다)",
            "handlingOwnerCurrent": "availabilityCurrent.available=false 일 때만 미검증 — 그 밖에는 지금 원천 ↔ 발행 ↔ ES 를 대조했다",
            "multiOption": "다중 SKU·옵션 지원 미완(product-content ContentQueries 는 SKU·옵션 1개일 때만 연결, hybrid-query 완전성은 대표 SKU 만) — 지금 LAN 은 전부 단일 SKU",
        },
    }
    pbc = {}
    for r in results:
        for c in {x["class"] for x in r["findings"]}:
            pbc[c] = pbc.get(c, 0) + 1
    summary["productsByClass"] = pbc  # 분류마다 고유 상품 수(필드 수 byClass 와 따로 — §4.1·C-5)
    summary["decisions"] = {pid: {"kind": d["kind"], "state": d["state"]} for pid, d in DECISIONS.items()}
    summary["productsClean_note"] = "찾은 문제가 없는 상품 수 — notVerified 항목(정렬·태그 등)은 검사하지 않았다"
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
