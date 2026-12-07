# 맥북에서 iSOL 운영

Colima의 `isol` 프로필에서 MySQL, MongoDB, `server-ledger`, `server-market`, 자녀·보호자 API, Caddy를 실행한다. 미션 전환을 켠 배포는 `server-mission`을 함께 실행한다. MySQL과 MongoDB는 Docker 볼륨에 저장한다. 브라우저 요청은 Caddy의 `/child/`, `/parent/`, `/api/child/`, `/api/parent/`로 들어온다. 호스트가 공개하는 로컬 포트는 `127.0.0.1:41800`이다.

## 최초 기동

1. Java 17로 프로젝트의 다섯 서비스 `bootJar`를 빌드한다. 자녀 웹은 `VITE_API_BASE_URL=/api/child VITE_OTHER_APP_URL=/parent/ npm run build -- --base=/child/`, 보호자 웹은 `VITE_API_BASE_URL=/api/parent VITE_OTHER_APP_URL=/child/ npm run build -- --base=/parent/`로 빌드한다.
2. `prepare.py`로 로컬 실행 디렉터리를 구성한다. 최초 실행에서 생성한 `.env`의 토큰과 비밀번호는 유지된다. 기본 SQL은 신규 MySQL 볼륨에서 실행한다. 기존 볼륨에 마이그레이션을 적용할 때는 별도로 대사한 뒤 도메인별 SQL을 적용한다.

```sh
# isol-backend/isol 디렉터리 기준
python3 ops/macos/prepare.py \
  --destination "$HOME/Library/Application Support/iSOL" \
  --child-dist ../../frontend/dist --parent-dist ../../frontend-B/dist
bash "$HOME/Library/Application Support/iSOL/start.sh"
```

Compose의 기본 실행 이미지는 Java 17 JAR에 맞춘다. Java 25로 빌드한 JAR을 운영할 경우 실행 디렉터리의 `.env`에 `ISOL_JAVA_IMAGE=eclipse-temurin:25-jre`를 설정한다.

메리츠 종목 마스터를 사용할 때는 `master/`에 국내·미국 `.mst` 파일을 배치하고 로컬 `.env`에 `ISOL_MERITZ_MASTER_DIR=/master`를 추가한다. 시세 서비스의 `.env`에는 `MERITZ_APP_KEY`, `MERITZ_APP_SECRET`, `MERITZ_MAC_ADDRESS`를 넣는다. 단말 MAC 주소는 구분자 없는 12자리 대문자 16진수다. 이 설정을 바꾼 뒤 `docker --context colima-isol compose up -d --no-deps market`으로 반영한다. [메리츠 공통 헤더](https://openapi.imeritz.com/apiservice/common)

MySQL 초기 비밀번호는 Docker 볼륨 생성 시 반영되므로 볼륨을 사용 중이면 파일과 DB 사용자 비밀번호를 같이 갱신한다.

`GET http://127.0.0.1:41800/api/child/auth/main`과 보호자의 `/api/parent/auth/main`이 둘 다 200을 반환하는지 확인한다. 재배포 시 바이너리나 Caddy 설정을 교체한 경우 해당 컨테이너를 재생성한다. MySQL과 MongoDB는 기존 볼륨을 유지한다.

## 원장 독립 배포

Caddy는 자녀·보호자 API에 직접 요청을 전달한다. 역할 API는 전용 네트워크의 `https://ledger:8083`에서 TLS 호스트 이름과 배포용 CA를 확인하고 기존 서비스 인증 키를 보낸다. 원장에는 호스트 포트를 지정하지 않는다. 원장과 MySQL 사이에는 별도 네트워크를 둔다. 구버전의 계좌 명령은 같은 `/internal/account/v1` 계약으로 처리한다.

`prepare.py`는 `ledger-tls/`에 CA와 원장 인증서를 준비한다. 이미 실행 중인 환경에서 인증서를 준비하거나 갱신할 때는 `python3 ops/macos/ledger_tls.py "$isol_runtime"`를 실행한다. `isol_runtime`은 해당 배포 디렉터리의 경로다. 만료까지 30일 이내이면 기존 공개 CA를 유지하고 원장 인증서를 갱신한다. CA 비밀키는 호스트에 보관하며 컨테이너에는 원장 서비스 키 쌍 또는 검증용 공개 CA만 연결한다.

같은 TLS 설정에서 원장 JAR이나 인증서를 바꾼 경우 배포 디렉터리에서 `docker --context colima-isol compose up -d --no-deps --force-recreate ledger`를 실행한다. 원장의 TLS 연결과 양쪽 API 응답을 확인한다. 자녀·보호자 API와 Caddy 컨테이너는 그대로 요청을 처리한다.

네트워크를 공유하던 배포에서 처음 전환할 때는 Compose, Caddy 설정, 역할 API와 원장 JAR을 한 세트로 백업한다. 새 설정과 JAR을 실행 경로에 놓고 `docker --context colima-isol compose up -d --no-deps --wait --wait-timeout 40 mysql`로 기존 MySQL 볼륨에 전용 네트워크를 붙인다. 이어서 `docker --context colima-isol compose up -d --no-deps --force-recreate ledger child parent web`으로 서비스 주소를 전환한다. 첫 전환은 MySQL과 역할 API 재기동이 필요하다.

첫 전환을 롤백할 때는 백업한 설정과 JAR을 복원한다. Compose에서 MySQL을 재기동해 준비 상태를 확인하고 원장을 먼저 재생성한 뒤 자녀·보호자 API와 Caddy를 재생성한다. 기존 볼륨을 계속 사용한다.

## 미션과 원장 조회 전환

새 배포에서는 실행 디렉터리의 `.env`에 `ISOL_ACCOUNT_SERVICE_READS_ENABLED=true`와 `ISOL_MISSION_REMOTE_ENABLED=true`를 넣고 실행한다. `start.sh`가 미션 프로필을 함께 켠다.

기존 볼륨을 사용하는 배포는 먼저 설정과 역할 API JAR, 원장 JAR을 보관한다. 새 산출물과 `prepare.py`가 준비한 파일을 배치하고 역할 API의 전환 플래그는 초기에는 끈다. 아래 명령은 실행 디렉터리에서 진행한다.

```sh
python3 migrate_mission.py
docker --context colima-isol compose up -d --no-deps --wait mysql mongo
docker --context colima-isol compose up -d --no-deps ledger
docker --context colima-isol compose --profile mission up -d --no-deps --wait --wait-timeout 120 mission
```

원장의 새 조회 경로와 미션 준비 상태를 확인한 뒤 `.env`에서 두 플래그를 모두 켜고 역할 API를 재생성한다. 각 역할 API와 기존 HTTPS 도메인을 확인한 뒤 이전 미션 DB 권한을 회수한다.

```sh
docker --context colima-isol compose up -d --no-deps --force-recreate child parent
python3 migrate_mission.py --exclusive
```

이전 역할 API로 되돌리기 전에 새 미션 등록·승인을 제어하고 미확정 보상을 원장과 대사한다. 대사 뒤 `python3 migrate_mission.py --legacy-writes`로 이전 경로에 필요한 미션 테이블 권한을 복구한다. 미션 서버만 교체할 때는 역할 API와 Caddy를 재시작하지 않고 `docker --context colima-isol compose --profile mission up -d --no-deps --force-recreate --wait mission`을 실행한다.

## 가입 계좌 복구 마이그레이션

기존 MySQL 볼륨은 `isol_external.account`에서 `user_sn, status` 조합의 중복을 확인하고 `server-common/src/main/resources/db/account/V3__one_account_per_user_and_type.sql`을 관리자 계정으로 한 번 적용한다. `SHOW INDEX FROM isol_external.account`에 `uq_isol_account_owner_status`가 있으면 적용이 끝난 상태다. 신규 볼륨은 `prepare.py`가 준비한 초기화 스크립트에서 적용한다. 기존 개발 DB도 같은 순서로 전환한다. `isol.account.initialize-schema`는 기존 계좌 테이블에 연결할 보조 테이블을 준비하는 옵션이다.

원장이 중단되면 가입에서 회원 정보를 먼저 확정하고 계좌 준비를 202 응답으로 안내한다. 로그인은 비밀번호를 확인한 뒤 빠진 계좌만 다시 준비한다. 보호자 지원금은 새 생활 계좌와 같은 원장 트랜잭션에서 한 번 확정된다.

## 고정 도메인과 HTTPS

Cloudflare 계정에서 등록한 도메인을 선택하고 관리형 Tunnel을 생성한다. 공개 호스트 이름의 전달 대상으로 `http://web:80`을 지정한다. Tunnel 토큰을 이 맥북 실행 디렉터리의 `.env`에 저장한 뒤 `start.sh`를 실행하면 Connector가 함께 기동한다. 브라우저와 Cloudflare 사이에서 등록 도메인의 인증서를 사용하고, Tunnel은 맥북에서 외부로 연결한다. [Cloudflare Tunnel 설정](https://developers.cloudflare.com/tunnel/get-started/)

Caddy는 관리형 Tunnel 전용 네트워크에서 전달한 HTTPS 정보를 두 API에 넘긴다. 기존 임시 Tunnel이 기본 Docker 네트워크에서 실행 중이면 `.env`의 `ISOL_PREVIEW_PROXY`에 그 컨테이너 IP를 `/32`로 지정한다. 배포 검증에서는 브라우저와 같은 `Origin` 헤더를 사용해 양쪽의 가입 전화번호 확인 POST도 확인한다.

```sh
cd "$HOME/Library/Application Support/iSOL"
docker --context colima-isol compose --profile public ps
```

고정 도메인에서 두 웹과 역할별 API 각각을 요청하고 인증서가 도메인에 대해 유효한지 확인한다. 임시 테스트 터널은 이름이 바뀔 수 있다. 맥북이 꺼지거나 잠들면 로컬 서버도 접속할 수 없다.

```sh
origin=https://isollearn.example
for role in child parent; do
  curl -fsS "$origin/api/$role/auth/useful-phone" \
    -H "Origin: $origin" -H 'Content-Type: application/json' \
    --data '{"phoneNum":"010-0000-9595"}'
done
```
