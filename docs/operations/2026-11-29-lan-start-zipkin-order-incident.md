# LAN 기동이 zipkin 에서 멈춤 — lan-power.sh 의 순서 잘못 (2026-11-29 오후)

## 증상
`bash deploy/lan/lan-power.sh start` 첫 실행이 첫 단계(9 관측)에서 멈춤.
```
300초 안에 준비 안 됨: pc1:zipkin-1(running/unhealthy) — 멈춤(감시는 꺼진 그대로 — 로그 확인 뒤 다시 start)
```
- zipkin 헬스체크: `Health check exceeded timeout (5s)` 반복.
- zipkin 로그: `es-logs/192.168.0.40:9200` 접속 시간 초과(`ConnectTimeoutException`).

## 원인
zipkin 의 저장소는 pc4 의 `es-logs` 인데(`STORAGE_TYPE`·`ES_HOSTS`), `lan-power.sh` 는 zipkin 을 9 단계(켤 때 맨 처음), `es-logs` 를 6 단계(뒤)에 두었다. 기다리는 대상이 아직 꺼져 있어 healthy 가 될 수 없다.
- `start` 를 실제로 끝까지 돌린 것이 이번이 처음이라 드러났다(`--dry-run` 은 준비 판정을 하지 않는다).

## 조치
- `deploy/lan/lan-power.sh` `tier_of`: zipkin 을 9 → **1 단계**(입구·보조 — 켤 때 마지막, 멈출 때 처음)로 옮김. 머리 주석도 고침.
- 다시 `start` → 남은 단계 모두 통과(exit 0). 이후 확인: 실행 101개(pc1 6·pc2 28·pc3 23·pc4 28·pc5 16), unhealthy·재시작 중 없음, 감시 `PMart LAN Watch` Ready, Vault unsealed.

## 영향
- 멈춘 채였던 LAN 의 기동이 한 번 중단된 것 외에 데이터·설정 영향 없음. 감시는 꺼진 그대로였으므로 끼어들지 않았다.

## 다른 환경에 주는 뜻
- PC 6 에 전한 공통 기동 순서(pmart-native `docs/pc6-setup.md` §4-1)는 zipkin 을 1단계 관측(`es` 보다 먼저)에 두었다 — 같은 잘못이다. zipkin 이 `es` 를 저장소로 쓰는 환경에서는 `es` 가 준비된 뒤에 켠다.

## 배운 점
- 기동 순서를 정할 때 "관측" 같은 분류가 아니라 **각 컨테이너가 기다리는 대상**(저장소·브로커)을 본다.
- 순서 스크립트는 실제 기동으로 확인하기 전에는 검증된 것으로 보지 않는다.
