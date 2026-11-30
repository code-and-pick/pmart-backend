# 네이티브 환경 비밀 — 드라이브 링크로 받기 (쓰는 법, 2026-11-29)

네이티브(PC 6·새 PC)에서 쓰는 비밀 파일 12개를 **암호화한 파일 하나**로 만들어 구글 드라이브에 두고, 필요한 PC 가 링크로 받아 푼다. LAN 환경은 바뀌지 않는다.

- 명령: `deploy/vault/native-secrets.sh` (이 파일 하나만 있으면 된다. Git Bash 의 bash·openssl·curl·tar)
- 파일·링크·암호의 값은 문서·대화·메시지·Git 에 남기지 않는다. **이 대화의 `!` 로 실행하지 않는다.**

## 묶음에 든 것 (12개)
| 파일 | 용도 |
|---|---|
| `toss-secret-key`, `toss-client-key` | 토스 결제(테스트) |
| `kakao-rest-api-key`, `kakao-mobility-rest-api-key` | 카카오 주소·경로 |
| `kakao-admin-key.txt`, `kakao-rider-admin-key.txt` | 카카오 Admin |
| `octomo-api-key.txt` | 휴대폰 번호 확인 |
| `pmart-123-firebase-adminsdk-*.json` | 푸시(FCM) |
| `rag-db-embedding-password`, `rag-docs-github-token`, `rag-docs-webhook-secret`, `rag-docs-smee-url` | RAG |

넣지 않은 것: LAN 전용 비밀(DB 비밀번호·서명키·인증서 등), `appconfig-bundle`, Vault 키·토큰. 앱 설정 파일(customer.env, google-services.json, debug.keystore 등)도 이 묶음에는 없다.

## 1. PC 1 — 묶음 만들기
별도 Git Bash 터미널에서:
```bash
cd /c/development/pmart-project/pmart-backend
bash deploy/vault/native-secrets.sh pack deploy/lan/.secrets /c/development/pmart-project/pmart-native-secrets.enc
```
- **새 암호**를 두 번 입력한다(직접 정하는 것, 12자 이상, 화면에 안 보임). 무작위 16자 이상이나 관련 없는 단어 4~5개를 권한다.
- `만듦: … (파일 12개)` 가 나오면 성공.
- 파일은 암호화된 바이너리라 열면 글자가 깨진다(정상). **편집기에서 저장하지 않는다.**

## 2. 드라이브에 올리기 (웹)
1. drive.google.com 에 업로드. unseal 키 파일·스냅샷과 **다른 폴더**.
2. 그 **파일**의 공유를 "링크가 있는 모든 사용자 — 뷰어"로 하고 링크를 복사(폴더 링크는 안 된다).
3. 암호는 링크와 **다른 곳**에 보관한다. 잊으면 파일을 열 수 없다(PC 1 에서 다시 만든다).

## 3. 받는 PC — 내려받아 풀기
```bash
bash native-secrets.sh fetch D:/pmart-keys
```
- 링크와 암호를 입력한다(숨김). `받음: 새로 N개 · 이미 같음 M개` 가 나오면 성공.
- **링크·암호를 저장해 두기(2026-11-30, 사용자 "구글드라이브 링크, 묶음 암호도 같이")** — 그 PC 에서 한 번:
  ```bash
  bash native-secrets.sh save
  ```
  링크·암호를 숨김 입력으로 받아 **실제로 내려받아 풀어 본 뒤** 맞을 때만 `<pmart-project>/.pmart-vault/native-secrets-url`·`native-secrets-pass`(PC 1 은 `C:\development\pmart-project\.pmart-vault\` — unseal 키 파일과 같은 폴더, 저장소 밖)에 저장한다(한 줄씩, 본인만 읽기). `<pmart-project>` 는 스크립트가 있는 저장소의 상위 폴더라 **저장소 안의 `deploy/vault/native-secrets.sh` 로 돌린다** — 저장소 밖으로 복사해 돌리면 `PMART_NATIVE_URL_FILE`·`PMART_NATIVE_PASS_FILE` 로 위치를 준다. 그 뒤 `fetch` 는 아무것도 묻지 않는다(없는 것만 묻는다).
  - **두 파일이 다 있으면 그 PC 에 들어온 사람은 묶음을 풀 수 있다**(평문을 두는 것과 거의 같다 — 사용자가 받아들임). 끄려면 두 파일을 지운다.
  - 드라이브에 새 버전을 올려도 링크가 같으면 그대로 된다. 암호를 바꿔 `pack` 하면 `save` 를 다시 한다.
- 이미 있는데 **내용이 다른** 파일은 덮어쓰지 않고 이름을 알려 준다(지우고 다시 받으면 바뀐다).
- 받은 폴더에는 **평문**이 남는다(지금 네이티브 `up.sh` 가 `SECRETS_DIR` 의 파일을 읽는 방식).

## 4. 값이 바뀌면
PC 1 에서 다시 `pack` → 드라이브의 같은 파일에 **새 버전 업로드**(링크 유지) → 받는 PC 에서 바뀐 파일을 지우고 `fetch`.

## 처음 한 번 확인 (PC 1 에서 받아 보기)
드라이브에 올린 뒤, PC 1 **별도 Git Bash 터미널**에서:
```bash
cd /c/development/pmart-project/pmart-backend
bash deploy/vault/native-secrets.sh fetch /c/development/pmart-project/fetch-test
```
1. `구글 드라이브 파일 링크`: 올린 `.enc` **파일**의 링크(공유 "링크가 있는 모든 사용자 — 뷰어")
2. `묶음 암호`: `pack` 때 정한 암호

성공하면:
```
받음: 새로 12개 · 이미 같음 0개 → /c/development/pmart-project/fetch-test
```
원본과 대조(값은 출력하지 않고 같은 개수만):
```bash
cd /c/development/pmart-project/fetch-test && n=0; for f in *; do cmp -s "$f" "/c/development/pmart-project/pmart-backend/deploy/lan/.secrets/$f" && n=$((n+1)) || echo "다름: $f"; done; echo "원본과 같음 $n개"
```
확인 뒤 **반드시 지운다**(평문):
```bash
cd /c/development/pmart-project && rm -rf /c/development/pmart-project/fetch-test
```

## 안 될 때
| 메시지 | 원인 |
|---|---|
| `폴더 링크다` | 파일을 우클릭해 링크를 복사한다(`/file/d/`) |
| `받은 것이 묶음 파일이 아니다` | 공유가 "제한됨"이라 로그인 화면이 받아짐 |
| `풀 수 없다` | 암호가 틀렸거나 파일이 깨짐(편집기 저장 등) |
| `원본에 없거나 빈 파일` | `pack` 의 원본 폴더에 12개가 다 없다 |

## 확인 범위
2026-11-29 가짜 파일 시험만 했다(만들기→받기 일치, 오류 경우 중단, 임시 폴더 안 남음). 이어서 **실제 구글 드라이브 링크로 PC 1 에서 받기 성공**(사용자 실행, 받은 12개가 원본과 모두 같음, 확인 폴더는 지움). **PC 6 에서의 실행은 확인 전.**

## 만든 묶음이 있는 곳 (2026-11-29)
- 원본: PC 1 `C:\development\pmart-project\pmart-native-secrets.enc`(사용자가 16:06 에 만듦, 파일 12개 분량)
- 사본: `C:\development\pmart-project\pmart-keys-pc6\`, `C:\development\pmart-project\pmart-key-pc6-ver2\` 맨 위(해시 대조). 각 폴더 README 에 설명.
- `pmart-keys-pc6.zip`(11-28)에는 들어 있지 않다. 드라이브에 올렸고, 링크로 `fetch` 해 원본 12개와 같은 것을 확인했다(2026-11-29).
