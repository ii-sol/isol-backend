<p align="center">
  <img src="docs/assets/isol-icon.png" width="64" height="64" alt="iSOL">
</p>
<h1 align="center">iSOL 백엔드</h1>
<p align="center">용돈을 벌고, 쓰고, 모으면서 가족과 함께 돈을 배웁니다.</p>
<p align="center">
  <a href="https://sinhan-isol.site/child/">자녀 데모</a> ·
  <a href="https://sinhan-isol.site/parent/">보호자 데모</a> ·
  <a href="#화면으로-보는-기능">화면으로 보는 기능</a>
</p>
<p align="center">
  <a href="https://github.com/ii-sol/frontend">자녀 웹</a> ·
  <a href="https://github.com/ii-sol/frontend-B">보호자 웹</a> ·
  <a href="isol/ops/macos/README.md">운영 가이드</a> ·
  <a href="isol/ops/e2e/README.md">검증 가이드</a>
</p>

## iSOL이 만드는 경험

iSOL은 초등학생부터 중학생까지의 자녀와 보호자가 함께 쓰는 조기 금융교육 서비스입니다. 자녀는 용돈과 미션으로 얻은 돈을 기록하고 저축과 지출을 계획합니다. 보호자는 요청의 이유와 금액을 보고 가족이 정한 약속에 따라 응답합니다. 신한투자증권 프로디지털 아카데미 3기 1조의 최종 프로젝트에서 출발했습니다.

| 자녀가 할 수 있는 일 | 보호자가 할 수 있는 일 |
| --- | --- |
| 용돈과 미션을 요청하고, 진행 상태와 입출금 기록 보기 | 알림에서 들어온 요청을 열고, 용돈 지급과 미션 완료 확인하기 |
| 돈 캘린더에 지출을 적고, 용돈일·상환일 확인하기 | 정기 용돈 약정, 대출 조건과 회차, 자녀가 공유한 저축 목표 살펴보기 |
| 생활 금융 문제를 풀고, 저축 목표와 계획 세우기 | 자녀를 연결하고, 선택한 자녀의 금융 활동을 함께 살펴보기 |
| 국내·미국 주식과 ETF를 살펴보고, 모의 환전·주문하기 | 자녀의 첫 매수 조건을 검토하고, 모의투자 결과 함께 보기 |

## 화면으로 보는 기능

자녀와 보호자가 테스트 계정으로 브라우저에서 실제 흐름을 실행한 화면입니다. 모의투자 화면은 검증용 시세를 사용했습니다. 화면을 누르면 크게 볼 수 있습니다.

### 미션 요청부터 보상 입금까지

자녀가 미션 내용을 적어 보호자에게 보냅니다. 보호자가 완료를 승인하면 보상 지급 결과가 미션 상세에 표시되고, 자녀는 계좌 입출금 내역에서 같은 보상을 확인할 수 있습니다.

<p align="center">
  <a href="docs/demo/mission-request.webp"><img src="docs/demo/mission-request.webp" width="228" alt="자녀가 심부름 미션을 요청할 보호자를 선택한 화면"></a>
  <a href="docs/demo/mission-approved.webp"><img src="docs/demo/mission-approved.webp" width="228" alt="보호자 화면의 미션 완료 승인과 50,000원 보상 지급 완료"></a>
  <a href="docs/demo/mission-ledger.webp"><img src="docs/demo/mission-ledger.webp" width="228" alt="자녀 계좌 입출금 내역의 50,000원 미션 보상"></a>
</p>

### 가족 송금

연결된 가족의 이름과 가린 계좌번호를 보고 수취인을 고릅니다. 보호자와 자녀 모두 송금할 수 있으며, 완료 화면에서 보낸 금액을 확인하거나 계좌 입출금 내역으로 이동할 수 있습니다.

<p align="center">
  <a href="docs/demo/family-recipient.webp"><img src="docs/demo/family-recipient.webp" width="256" alt="자녀가 송금할 수취인으로 연결된 보호자를 선택하는 화면"></a>
  <a href="docs/demo/transfer-receipt.webp"><img src="docs/demo/transfer-receipt.webp" width="256" alt="2,000원 송금이 완료된 화면과 계좌 입출금 내역 버튼"></a>
</p>

### 돈 캘린더

자녀와 보호자는 날짜별로 지출, 용돈, 대출과 상환 일정을 확인할 수 있습니다. 아래 화면에서는 보호자가 자녀의 모의 매매와 환전 기록을 해당 날짜에서 살펴봅니다.

[![보호자 돈 캘린더의 월간 달력과 선택한 날짜의 국내·미국 모의 매매 및 환전 내역](docs/demo/money-calendar.webp)](docs/demo/money-calendar.webp)

### 국내·미국 주식과 ETF 모의투자

자녀가 종목의 차트와 호가를 확인하고, 모의 환전 후 미국 종목을 주문할 수 있습니다. 아래의 애플 화면에서 개장 전 시세와 일봉을 볼 수 있으며, 보호자 웹에서는 자녀의 주문과 보유 종목을 확인할 수 있습니다.

[![자녀 모의투자 화면의 애플 주식, 개장 전 시세, 일봉 차트와 모의 주문](docs/demo/us-market.webp)](docs/demo/us-market.webp)

용돈 요청과 정기 약정, 대출 심사, 저축 목표와 생활 금융 연습 화면도 각 역할의 README에서 볼 수 있습니다. [자녀 웹 화면](https://github.com/ii-sol/frontend#화면으로-보는-기능) · [보호자 웹 화면](https://github.com/ii-sol/frontend-B#화면으로-보는-기능)

## 서비스 구조

이 저장소는 Spring Boot와 Java로 역할별 API 및 독립 업무 서비스를 제공합니다. MySQL은 계좌·업무 데이터를, MongoDB는 알림을 저장합니다. 역할별 API는 인증과 화면 데이터를 조합하며, Caddy가 같은 주소에서 두 웹과 API의 경로를 연결합니다.

```mermaid
flowchart LR
  Child["자녀 웹 /child/"] --> Caddy["Caddy"]
  Guardian["보호자 웹 /parent/"] --> Caddy
  Caddy --> ChildAPI["자녀 API"]
  Caddy --> GuardianAPI["보호자 API"]
  ChildAPI --> Domain["내부 업무 API"]
  GuardianAPI --> Domain
  Domain --> Ledger["계좌 원장"]
  Domain --> Mission["미션"]
  Domain --> Market["메리츠 시세"]
  Ledger --> LedgerDB[("계좌 스키마 · MySQL")]
  Mission --> MissionDB[("미션·Outbox · MySQL")]
  Mission -->|보상 지급| Ledger
  Mission -->|알림 전달| Inbox[("알림 · MongoDB")]
  GuardianAPI --> Inbox
  Market --> Meritz["메리츠 Open API"]
```

| 모듈 | 담당 업무 |
| --- | --- |
| [server-child](isol/server-child) · [server-parent](isol/server-parent) | 자녀와 보호자의 인증, 권한, 요청 처리와 화면 조회 |
| [server-ledger](isol/server-ledger) | 생활 계좌 개설, 잔액·입출금 조회, 이체와 원장 영수증 |
| [server-mission](isol/server-mission) | 미션 요청·수락·완료, 보상 지급 상태, 재전송 가능한 알림 |
| [server-market](isol/server-market) | 국내·미국 종목, 시세, 차트, 호가, 환율 데이터 |
| [server-common](isol/server-common) | 역할별 공통 계약과 권한, 용돈·대출·모의 주문 등 역할 API에서 동작하는 업무 코드 |

독립 미션과 원장 조회를 켠 구성이 위 그림에 해당합니다. 원장과 미션은 전용 DB 계정과 각각의 `/internal/account/v1`, `/internal/mission/v1` 계약을 사용합니다. 맥북에서는 한 MySQL 인스턴스에 여러 업무 스키마를 두며, 미션은 가족관계를 전용 읽기 권한으로 확인합니다. 자녀와 보호자 웹은 화면 흐름과 권한 검증이 달라 따로 빌드합니다. [Compose 구성](isol/ops/macos/compose.yaml) · [DB 권한](isol/ops/macos/mysql-grants.sh)

## 개발 중 해결한 문제

| 문제 | 처리 방식 |
| --- | --- |
| 가족에게 보낼 때마다 계좌번호를 물어보고 입력해야 했습니다. | 연결된 가족의 이름과 가운데를 가린 계좌번호를 표시합니다. 서버가 현재 가족관계와 수취 계좌를 다시 확인합니다. 같은 이체 요청 키로 재시도하면 기존 영수증을 돌려줍니다. |
| 미션을 저장한 뒤 알림 저장소에 장애가 나면 보호자가 요청을 놓칠 수 있었습니다. | 미션 변경과 발송할 이벤트를 MySQL의 한 트랜잭션에 저장합니다. 전달 작업이 복구되면 같은 알림을 한 번만 반영합니다. 완료 승인 후 보상은 원장에서 미션 ID당 한 번 지급하며, 지급 대기와 잔액 부족을 화면에 표시합니다. |
| 미국 시간외 등락을 전일 종가로 계산하면 장이 끝난 뒤 새로 생긴 변화가 섞였습니다. | 개장 전에는 직전 거래일 종가, 시간외에는 미국 동부 거래일의 정규장 종가와 비교합니다. 비교할 종가가 없으면 가격과 조회 시각을 표시합니다. |

[가족 송금 구현](isol/server-common/src/main/java/shinhan/server_common/domain/account/service/AccountTransferService.java) · [미션과 Outbox 구현](isol/server-mission/src/main/java/shinhan/mission) · [시세 구현](isol/server-common/src/main/java/shinhan/server_common/domain/simulation/market/MeritzMarketData.java)

## 로컬에서 실행하기

세 저장소를 같은 디렉터리에 내려받습니다. 백엔드는 JDK 17, 프런트엔드는 Node.js와 npm으로 빌드합니다. 아래 전체 실행 예시는 macOS의 Colima, Docker Compose, Python 3를 사용합니다.

```sh
git clone https://github.com/ii-sol/isol-backend.git
git clone https://github.com/ii-sol/frontend.git
git clone https://github.com/ii-sol/frontend-B.git

(cd frontend && npm ci && VITE_API_BASE_URL=/api/child VITE_OTHER_APP_URL=/parent/ npm run build -- --base=/child/)
(cd frontend-B && npm ci && VITE_API_BASE_URL=/api/parent VITE_OTHER_APP_URL=/child/ npm run build -- --base=/parent/)

cd isol-backend/isol
./gradlew :server-child:bootJar :server-parent:bootJar :server-ledger:bootJar :server-market:bootJar :server-mission:bootJar

isol_demo_dir="$(mktemp -d "${TMPDIR:-/tmp}/isol-demo.XXXXXX")"
python3 ops/macos/prepare.py --destination "$isol_demo_dir" \
  --child-dist ../../frontend/dist --parent-dist ../../frontend-B/dist
cat >> "$isol_demo_dir/.env" <<'EOF'
ISOL_WEB_PORT=41810
ISOL_TUNNEL_SUBNET=172.29.242.0/28
ISOL_ACCOUNT_SERVICE_READS_ENABLED=true
ISOL_MISSION_REMOTE_ENABLED=true
EOF
COMPOSE_PROJECT_NAME=isol-demo bash "$isol_demo_dir/start.sh"
```

자녀 웹은 `http://localhost:41810/child/`, 보호자 웹은 `http://localhost:41810/parent/`에서 엽니다. 테스트용 DB와 내부 서비스 인증 설정은 준비 스크립트가 생성합니다. 종목 시세·호가를 연결할 때는 메리츠 API 설정이 필요하며, 브라우저 E2E는 별도 Compose 프로젝트의 테스트 시세를 사용할 수 있습니다. 실제 도메인 연결과 기존 볼륨 업그레이드는 운영 가이드를 따릅니다. [운영 가이드](isol/ops/macos/README.md) · [테스트 시세와 E2E](isol/ops/e2e/README.md)

## 배포와 검증

2026년 12월 8일 맥북 운영 환경에 독립 미션, 원장 조회와 가족 송금을 적용했습니다. 양쪽 역할의 HTTPS 페이지와 DB 연결을 확인하고 역할 API의 직접 미션 DB 권한을 회수했습니다. [자녀 웹](https://sinhan-isol.site/child/) · [보호자 웹](https://sinhan-isol.site/parent/)

```sh
# isol-backend/isol
./gradlew :server-common:test :server-ledger:test :server-mission:test
```

역할 API의 DB 통합 테스트는 격리된 MySQL과 MongoDB 환경에서 실행합니다. 2026년 12월 8일 운영과 분리된 Compose 환경에서 다음을 확인했습니다.

- 원장·미션·시세를 한 서비스씩 중단하고 복구했습니다. 중단된 서비스에 의존하는 요청은 오류를 반환했고, 로그인과 독립된 기능은 계속 사용할 수 있었습니다.
- 알림 저장소가 중단된 동안 생성한 미션을 보존했습니다. 서비스 재시작 뒤 보호자 알림이 한 건 도착했고, 잔액 보충과 동시 승인 재시도 뒤에도 미션 보상은 한 번 지급됐습니다.
- 이전과 현재의 역할 API JAR을 순차로 교체해도 세션, 송금 영수증과 기존 미션을 확인할 수 있었습니다. Chromium과 WebKit에서 가족 송금, 미션, 용돈·대출, 금융 연습과 국내·미국 모의투자 흐름을 검증했습니다. 320·768·1440px에서 라우트와 화면 상태 672건을 검사했습니다.

[E2E 시나리오와 실행 방법](isol/ops/e2e/README.md)

세 저장소를 함께 관리하는 작업 폴더의 `docs/isol-msa-final-design.md`는 서비스 분리 범위를, `docs/isol-investment-verification-2026-12-08.md`는 모의투자 검증과 화면 캡처를 담고 있습니다.

## 원 프로젝트 팀

프로디지털 아카데미 3기 1조 · 2024년 6월 25일 최종 발표 자료 기준

| 이름 | 역할과 담당 기능 |
| --- | --- |
| 김현수 | PM · 백엔드 투자, 외부 API, 메시지 브로커 |
| 김미래 | 서기 · 백엔드 계좌, 용돈, 알림 |
| 박예린 | 백엔드 회원, 미션, DB 설정 |
| 박지민 | 프런트엔드 회원, 미션, 용돈 |
| 양은수 | 프런트엔드 투자, 알림 |
| 정우성 | CTO · 프런트엔드와 백엔드 대출, 계좌이체, 배포 |
