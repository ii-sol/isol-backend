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
| `npm run test:mission` | 두 방향의 미션 요청과 응답, 완료 보상, 금액 표시, 파비콘, 라우팅 제목, 지연된 화면의 스켈레톤 |
| `npm run test:identity` | 회원가입·로그인, 세션 갱신·로그아웃, 프로필, 가족 연결·관리·해제, 알림 |
| `npm run test:payment` | 양쪽 가족 송금, 계좌번호 직접 입력, 영수증·입출금 내역, 용돈, 대출 |
| `npm run test:learning-market` | 돈 캘린더, 저축 목표와 공유, 금융 연습, 모의 환전·투자·승인 |
| `npm run test:family-transfer-ui` | UI 로컬 프리뷰에서 마스킹, 재시도, 응답 오류와 빈 목록, 모바일·데스크톱 |

모의투자 검증은 `node learning-market-provider.cjs`가 만드는 테스트 전용 Caddy 구성을 사용합니다. 일회용 Compose의 `market` 서비스에 Caddy 이미지를 지정하고, 생성한 구성을 `/etc/caddy/Caddyfile`에 읽기 전용으로 마운트합니다. 실행 명령은 `caddy run --config /etc/caddy/Caddyfile --adapter caddyfile`입니다. 실제 메리츠 API 검증은 공개 화면에서 시세·일봉·분봉·호가를 조회하는 별도 확인으로 진행합니다.

`ISOL_E2E_TRANSFERS_ONLY=1`을 지정하면 `npm run test:payment`를 계좌 송금과 이전 투자 제안 확인까지만 실행합니다. 실제 API에 요청하며 보호자와 자녀의 송금 선택지에 계좌번호 전체가 노출되지 않는지, 가족 식별자로 송금하고 같은 영수증을 다시 읽을 수 있는지 확인합니다. `test:family-transfer-ui`는 기본적으로 `127.0.0.1:43111/child/`와 `127.0.0.1:43112/parent/`의 프리뷰를 띄워 모의 응답으로 비교합니다. 프리뷰 오리진을 `ISOL_E2E_CHILD_UI`와 `ISOL_E2E_PARENT_UI`에 지정할 수 있습니다.

## 서비스 장애와 배포 호환성

아래 검증은 Compose 서비스를 중단하거나 교체합니다. 같은 프로젝트에서 각 검증을 순서대로 실행합니다. 기본 Compose와 오버라이드에는 현재 버전 역할 서버, 원장, 독립 미션 및 테스트 시세 서비스가 정상 실행되어 있어야 합니다.

```sh
export ISOL_E2E_COMPOSE_FILES=compose.yaml,learning-market.override.yaml
export ISOL_E2E_PREVIOUS_CHILD_JAR="/path/to/previous/server-child.jar"
export ISOL_E2E_PREVIOUS_PARENT_JAR="/path/to/previous/server-parent.jar"

npm run test:msa-compatibility
npm run test:mission-isolation
ISOL_E2E_CHECK_LEDGER_READS=1 ISOL_E2E_CHECK_MARKET=1 npm run test:ledger
```

- `test:ledger`는 원장 중단 중 두 역할의 로그인·미션을 조회하고, 계좌 개설 지연 복구, 영수증 재조회와 잔액 보존을 확인합니다. 원격 조회가 활성화된 환경에 `ISOL_E2E_CHECK_LEDGER_READS=1`을 지정하면 원장 중단에 따른 조회 응답 `503`과 복구까지 확인합니다. `ISOL_E2E_CHECK_MARKET=1`은 시세 중단도 확인합니다.
- `test:mission-isolation`은 미션이 중단되어도 용돈 알림과 계좌를 사용하는지, 알림 저장소가 중단된 동안 들어온 요청이 미션 재시작 후 한 번 배달되는지, 잔액 보충 후 승인 재시도로 미션 보상이 한 번 지급되는지 확인합니다.
- `test:msa-compatibility`는 실제 이전 자녀·보호자 JAR을 실행해 현재 원장에 송금하고 조회한 뒤 각 역할을 현재 버전으로 복구합니다. 세션, 기존 응답 필드, 송금 영수증과 이전 미션 기록을 확인합니다. 원장·시세·미션·웹 컨테이너의 실행 인스턴스가 유지되어야 합니다.

이전 역할 JAR은 미션 스키마에 직접 기록하므로 `test:msa-compatibility`는 미션 쓰기 권한을 전용 계정으로 제한하기 전에 실행합니다. 현재 역할 JAR을 복구한 뒤 권한을 제한하고 나머지 검증을 실행할 수 있습니다.

독립 미션 환경에서 `ISOL_E2E_EXPECT_MISSION_REWARD=1 npm run test:mission`을 실행하면 승인 응답의 지급 대기 상태, 브라우저의 지급 완료 표시와 두 계좌의 미션 보상 내역까지 확인합니다.

운영과 동시에 실행하는 일회용 환경은 고유한 `ISOL_WEB_PORT`와 `ISOL_TUNNEL_SUBNET`을 사용합니다. Compose 오버라이드를 사용 중이면 `ISOL_E2E_COMPOSE_FILES=compose.yaml,learning-market.override.yaml`처럼 파일 목록을 지정합니다.

## 화면 경로 검증

`npm run test:routes`는 연결된 테스트 계정으로 읽기 전용 화면을 확인합니다. `ISOL_E2E_ROUTE_CHILD_PHONE`, `ISOL_E2E_ROUTE_PARENT_PHONE`, `ISOL_E2E_ROUTE_PIN`은 일회용 환경의 계정을 지정합니다. 이전 테스트가 만든 영수증과 미션 등의 번호를 스크립트에 전달하면 상세 화면도 확인할 수 있습니다.
