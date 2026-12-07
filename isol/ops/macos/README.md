# 맥북에서 iSOL 운영

Colima의 `isol` 프로필에서 MySQL, MongoDB, `server-ledger`, `server-market`, 자녀·보호자 API, Caddy를 실행한다. MySQL과 MongoDB는 Docker 볼륨에 저장한다. 브라우저 요청은 Caddy의 `/child/`, `/parent/`, `/api/child/`, `/api/parent/`로 들어온다. 호스트가 공개하는 로컬 포트는 `127.0.0.1:41800`이다.

## 최초 기동

1. Java 17로 프로젝트의 네 서비스 `bootJar`를 빌드한다. 자녀 웹은 `VITE_API_BASE_URL=/api/child VITE_OTHER_APP_URL=/parent/ npm run build -- --base=/child/`, 보호자 웹은 `VITE_API_BASE_URL=/api/parent VITE_OTHER_APP_URL=/child/ npm run build -- --base=/parent/`로 빌드한다.
2. `prepare.py`로 로컬 실행 디렉터리를 구성한다. 최초 실행에서 생성한 `.env`의 토큰과 비밀번호는 유지된다. 기본 SQL은 신규 MySQL 볼륨에서 실행한다. 기존 볼륨에 마이그레이션을 적용할 때는 별도로 대사한 뒤 도메인별 SQL을 적용한다.

```sh
# isol-backend/isol 디렉터리 기준
python3 ops/macos/prepare.py \
  --destination "$HOME/Library/Application Support/iSOL" \
  --child-dist ../../frontend/dist --parent-dist ../../frontend-B/dist
bash "$HOME/Library/Application Support/iSOL/start.sh"
```

메리츠 종목 마스터를 사용할 때는 `master/`에 국내·미국 `.mst` 파일을 배치하고 로컬 `.env`에 `ISOL_MERITZ_MASTER_DIR=/master`를 추가한다. 시세 서비스의 `.env`에는 `MERITZ_APP_KEY`, `MERITZ_APP_SECRET`, `MERITZ_MAC_ADDRESS`를 넣는다. 단말 MAC 주소는 구분자 없는 12자리 대문자 16진수다. 이 설정을 바꾼 뒤 `docker --context colima-isol compose up -d --no-deps market`으로 반영한다. [메리츠 공통 헤더](https://openapi.imeritz.com/apiservice/common)

MySQL 초기 비밀번호는 Docker 볼륨 생성 시 반영되므로 볼륨을 사용 중이면 파일과 DB 사용자 비밀번호를 같이 갱신한다.

`GET http://127.0.0.1:41800/api/child/auth/main`과 보호자의 `/api/parent/auth/main`이 둘 다 200을 반환하는지 확인한다. 재배포 시 바이너리나 Caddy 설정을 교체한 경우 해당 컨테이너를 재생성한다. MySQL과 MongoDB는 기존 볼륨을 유지한다.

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
