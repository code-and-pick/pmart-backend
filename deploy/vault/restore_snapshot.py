"""**비어 있는(초기화 안 된)** Vault 에 Raft 스냅샷을 복원한다(2026-11-29).

  python restore_snapshot.py <Vault 주소> <CA 파일> <스냅샷: 파일 경로 | 링크가 든 파일 @경로>

- 이미 초기화된 Vault 에는 아무것도 하지 않는다(덮어쓰기 사고 방지).
- 임시 init(키 1개) → unseal → snapshot-force. 임시 키·토큰은 메모리에서만 쓰고 버린다.
- 복원 뒤 Vault 는 **원래 키**로 sealed 가 된다 — 자동 unseal(restart) 또는 unseal.
- 링크·키·토큰은 출력하지 않는다.
"""
import json
import re
import ssl
import sys
import time
import urllib.error
import urllib.request


def fetch_snapshot(source):
    if not source.startswith("@"):
        return open(source, "rb").read()
    url = open(source[1:], encoding="utf-8-sig").read().strip()
    if not url.startswith("file://"):
        m = re.search(r"/file/d/([A-Za-z0-9_-]+)", url) or re.search(r"[?&]id=([A-Za-z0-9_-]+)", url)
        if not url.startswith("https://drive.google.com/") or not m:
            sys.exit("구글 드라이브 파일 링크가 아니다 — 중단")
        url = f"https://drive.google.com/uc?export=download&id={m.group(1)}"
    try:
        with urllib.request.urlopen(url, timeout=60) as res:
            return res.read()
    except Exception as e:  # 링크가 메시지에 섞이지 않게 종류만
        sys.exit(f"스냅샷 내려받기 실패: {type(e).__name__}")


def main():
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    uri, ca, source = sys.argv[1].rstrip("/"), sys.argv[2], sys.argv[3]
    context = ssl.create_default_context(cafile=ca) if uri.startswith("https:") else None

    def call(method, path, body=None, token=None, raw=None):
        req = urllib.request.Request(f"{uri}/v1/{path}", method=method)
        if token:
            req.add_header("X-Vault-Token", token)
        data = raw if raw is not None else (None if body is None else json.dumps(body).encode())
        try:
            with urllib.request.urlopen(req, data, timeout=120, context=context) as res:
                text = res.read()
        except urllib.error.HTTPError as e:
            sys.exit(f"Vault 오류 {e.code} ({path}): {e.read().decode('utf-8', 'ignore')[:300]}")
        return json.loads(text) if text else {}

    if call("GET", "sys/init")["initialized"]:
        sys.exit("이 Vault 는 이미 초기화돼 있다 — 빈 Vault 에만 복원한다. 아무것도 하지 않음")
    snapshot = fetch_snapshot(source)
    if snapshot[:2] != b"\x1f\x8b":
        sys.exit("받은 것이 스냅샷이 아니다(공유가 '제한됨'이면 로그인 화면이 받아진다) — 아무것도 하지 않음")
    print(f"스냅샷 {len(snapshot)} bytes")

    made = call("PUT", "sys/init", {"secret_shares": 1, "secret_threshold": 1})
    temp_key, temp_token = made["keys_base64"][0], made["root_token"]
    call("PUT", "sys/unseal", {"key": temp_key})
    for _ in range(60):  # Raft 리더가 될 때까지
        status = call("GET", "sys/leader")
        if status.get("is_self"):
            break
        time.sleep(1)
    else:
        sys.exit("임시 Vault 가 리더가 되지 않는다 — 중단")
    call("POST", "sys/storage/raft/snapshot-force", token=temp_token, raw=snapshot)
    del temp_key, temp_token
    for _ in range(60):
        if call("GET", "sys/seal-status")["sealed"]:
            break
        time.sleep(1)
    print(f"복원 끝 — sealed={call('GET', 'sys/seal-status')['sealed']}. Vault 를 다시 시작하면 자동 unseal, 아니면 원래 키로 unseal")


if __name__ == "__main__":
    main()
