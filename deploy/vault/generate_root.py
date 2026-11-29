"""루트 토큰 새로 만들기(vault-remote.sh generate-root 가 부른다).

사용: generate_root.py <Vault 주소> <CA 파일> <저장 파일>   — unseal 키 2개는 표준입력(한 줄에 하나).
루트 토큰은 화면·명령줄·로그에 내지 않고 <저장 파일>에만 쓴다. OTP·키도 메모리에서만 쓴다.
"""
import base64
import json
import os
import ssl
import sys
import time
import urllib.error
import urllib.request


def main():
    if len(sys.argv) != 4:
        sys.exit("사용: generate_root.py <Vault 주소> <CA 파일> <저장 파일>")
    uri, ca, out = sys.argv[1].rstrip("/"), sys.argv[2], sys.argv[3]
    keys = [line.strip() for line in sys.stdin if line.strip()]
    if len(keys) < 2:
        sys.exit("unseal 키 2개가 필요하다 — 중단")
    context = ssl.create_default_context(cafile=ca) if uri.startswith("https:") else None

    def call(method, path, body=None, token=None):
        req = urllib.request.Request(f"{uri}/v1/{path}", method=method)
        if token:
            req.add_header("X-Vault-Token", token)
        data = None
        if body is not None:
            data = json.dumps(body).encode()
            req.add_header("Content-Type", "application/json")
        try:
            with urllib.request.urlopen(req, data, timeout=15, context=context) as res:
                raw = res.read()
        except urllib.error.HTTPError as e:
            try:
                errors = "; ".join(json.load(e).get("errors", []))
            except ValueError:
                errors = ""
            sys.exit(f"Vault 오류 {e.code} ({path}): {errors}")
        except urllib.error.URLError as e:
            sys.exit(f"Vault 접속 실패({uri}): {e.reason}")
        return json.loads(raw) if raw else {}

    if call("GET", "sys/seal-status")["sealed"]:
        sys.exit("Vault 가 sealed 다 — 먼저 unseal")
    if call("GET", "sys/generate-root/attempt").get("started"):
        sys.exit("이미 진행 중인 generate-root 가 있다 — 누가 하는지 확인한 뒤 다시(취소: DELETE sys/generate-root/attempt)")

    # 저장할 수 없으면 만들기 전에 멈춘다(만든 토큰을 잃지 않게)
    tmp = out + ".tmp"
    os.close(os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600))

    attempt = call("PUT", "sys/generate-root/attempt", {})
    done = False
    try:
        encoded = ""
        for key in keys:
            step = call("PUT", "sys/generate-root/update", {"key": key, "nonce": attempt["nonce"]})
            if step.get("complete"):
                encoded = step.get("encoded_token") or step.get("encoded_root_token")
                break
        if not encoded:
            sys.exit("키를 다 넣었는데 끝나지 않았다(같은 키 두 번?) — 취소")
        raw = base64.b64decode(encoded + "=" * (-len(encoded) % 4))
        otp = attempt["otp"].encode()
        if len(raw) != len(otp):
            sys.exit("토큰을 풀 수 없다(OTP 길이 다름) — 중단")
        token = bytes(a ^ b for a, b in zip(raw, otp)).decode()
        done = True
    finally:
        if not done:
            call("DELETE", "sys/generate-root/attempt")
            os.remove(tmp)

    if os.path.exists(out):
        os.replace(out, f"{out}.bak-{time.strftime('%Y%m%d-%H%M%S')}")
    with open(tmp, "w", encoding="ascii", newline="\n") as f:
        f.write(token + "\n")
    os.replace(tmp, out)

    info = call("GET", "auth/token/lookup-self", token=token)["data"]
    print(f"루트 토큰 저장: {out} — 정책 {info['policies']}, 만료 {'없음' if not info.get('ttl') else info['ttl']}")


if __name__ == "__main__":
    main()
