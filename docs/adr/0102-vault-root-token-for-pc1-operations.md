# ADR-0102 LAN Vault 의 PC 1 운영(배포·관리)은 루트 토큰을 쓴다

- 상태: **승인** (2026-11-29, 사용자 결정)
- 대체: **ADR-0100 결정 8 의 "root 토큰은 초기 설정 뒤 폐기. 평소에는 관리자 토큰(`pmart-admin`)"** 부분. 결정 8 의 나머지(unseal 키 3개·해제 2개, 감사 로그, 스냅샷)는 유지.
- 유지: **ADR-0101 결정 4** — config-server 는 읽기 전용 AppRole 하나. 루트 토큰을 config-server·서비스에 넣지 않는다.
- 관련: ADR-0100, ADR-0101, `docs/vault/vault-server.md`

## 배경
- 관리자 토큰(`pmart-admin`)·배포 토큰(`pmart-deployer`)은 32일 주기라 갱신하지 않으면 만료된다. 사용자는 만료가 없기를 원한다.
- 주기를 길게 하려면 token 마운트의 상한(768시간)을 늘려야 한다(2026-11-29 임시 Vault 시험). 개발·공부용 LAN 이고 운영자는 한 사람이다.

## 결정
1. 루트 토큰을 `vault operator generate-root`(`vault-remote.sh generate-root`, unseal 키 2개)로 만들어 PC 1 `deploy/lan/.secrets/vault-root-token`(git 제외)에 둔다. **폐기하지 않는다.**
2. 배포(`render.sh`)와 PC 1 의 Vault 작업은 이 파일을 읽는다.
3. token 마운트 상한은 기본 768시간 그대로 둔다.
4. 옛 `pmart-admin`·`pmart-deployer` 토큰은 **폐기하지 않는다**(사용자). 갱신하지 않으면 32일 주기로 만료된다.

## 대안
- 장기 주기 `pmart-deployer` 토큰(상한 늘림): 권한은 작지만 Vault 전체 설정(상한)을 바꿔야 한다. 2026-11-29 한때 적용했다가(사용자 확인 없이 10년) 폐기·원복했다.
- 32일 갱신 유지: 갱신을 잊으면 배포가 멈춘다.

## 결과
- 루트 토큰 파일이 새면 **Vault 전체를 읽고 바꾸고 지울 수 있다.** 그 파일은 PC 1 밖으로 옮기지 않는다.
- 감사 로그에서 배포와 관리 작업이 모두 `root` 로 보여 구분되지 않는다.
- `vault-remote.sh deployer-token`·`vault-deployer-token` 파일은 평소에 쓰지 않는다.
