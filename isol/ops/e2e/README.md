# iSOL E2E 회귀 검증

실제 API와 DB를 사용하는 자녀·보호자 브라우저 검증입니다. 새 테스트 계정과 거래 기록을 생성하므로 별도 볼륨을 가진 일회용 로컬 Compose 프로젝트에서 실행합니다. 브로커 키와 공개 터널 없이 테스트 환경을 구성합니다.

```sh
npm ci
npx playwright install chromium webkit

export ISOL_E2E_ISOLATED=1
export ISOL_E2E_BASE_URL=http://127.0.0.1:41810
export ISOL_E2E_RUNTIME="/path/to/disposable/isol-e2e"
export ISOL_E2E_PROJECT=isol-e2e-money

npm test
```

테스트 프런트는 `/child/`와 `/parent/`에 빌드합니다. 해당 브라우저에서 호출하는 API는 각각 `/api/child`와 `/api/parent`입니다. Compose 프로젝트에는 운영 DB와 공유하는 볼륨을 사용하지 않습니다. 송금·대출 시나리오가 테스트 계정에만 잔액을 준비하도록 `ISOL_E2E_RUNTIME`에는 일회용 Compose 디렉터리를 지정합니다.

| 스크립트 | 확인 범위 |
| --- | --- |
| `npm run test:mission` | 두 방향의 미션 요청과 응답, 5자리 계정 번호, 금액 표시, 파비콘, 라우팅 제목, 지연된 화면의 스켈레톤 |
| `npm run test:identity` | 회원가입·로그인, 세션 갱신·로그아웃, 프로필, 가족 연결·관리·해제, 알림 |
| `npm run test:payment` | 양쪽 송금·입출금 내역, 용돈 요청·정기 용돈, 대출 신청·처리·상환 |
| `npm run test:learning-market` | 돈 캘린더, 저축 목표와 공유, 금융 연습, 모의 환전·투자·승인 |

모의투자 검증은 `node learning-market-provider.cjs`가 만드는 테스트 전용 Caddy 구성을 사용합니다. 일회용 Compose의 `market` 서비스에 Caddy 이미지를 지정하고, 생성한 구성을 `/etc/caddy/Caddyfile`에 읽기 전용으로 마운트합니다. 실행 명령은 `caddy run --config /etc/caddy/Caddyfile --adapter caddyfile`입니다. 실제 메리츠 API 검증은 공개 화면에서 시세·일봉·분봉·호가를 조회하는 별도 확인으로 진행합니다.

`npm run test:ledger`는 일회용 환경의 원장 컨테이너를 중단하고 교체합니다. 두 역할의 로그인·미션 조회, 원장 TLS와 네트워크 분리, 송금 재시도의 잔액과 영수증, 지연된 가입 계좌 개설을 검증합니다. `ISOL_E2E_CHECK_MARKET=1`을 지정하면 시세 서버를 중단했을 때 두 역할의 계좌·미션이 계속 열리는지도 확인합니다.

운영과 동시에 실행하는 일회용 환경은 고유한 `ISOL_WEB_PORT`와 `ISOL_TUNNEL_SUBNET`을 사용합니다. Compose 오버라이드를 사용 중이면 `ISOL_E2E_COMPOSE_FILES=compose.yaml,learning-market.override.yaml`처럼 파일 목록을 지정합니다.

## 화면 경로 검증

`npm run test:routes`는 연결된 테스트 계정으로 읽기 전용 화면을 확인합니다. `ISOL_E2E_ROUTE_CHILD_PHONE`, `ISOL_E2E_ROUTE_PARENT_PHONE`, `ISOL_E2E_ROUTE_PIN`은 일회용 환경의 계정을 지정합니다. 이전 테스트가 만든 영수증과 미션 등의 번호를 스크립트에 전달하면 상세 화면도 확인할 수 있습니다.
