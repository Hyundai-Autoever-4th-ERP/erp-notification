# 현대파츠 ERP · 알림

허용된 서비스가 보낸 업무 이벤트를 직원별 인앱 알림으로 저장한다. 직원은 자신의 알림을 조회하고 읽음 처리할 수 있고, 관리자는 수신자와 이벤트 종류별로 전체 알림을 조회할 수 있다.

## API

| 메서드 | 경로 | 기능 | 권한 |
| --- | --- | --- | --- |
| GET | `/api/v1/notifications` | 내 알림 목록. `read`로 읽음 여부 필터 | 로그인 사용자 |
| PATCH | `/api/v1/notifications/{id}/read` | 최초 읽음 시각 기록. 다시 호출해도 같은 시각 반환 | 수신자 본인 |
| GET | `/api/v1/notifications/admin` | 사번·이벤트 종류·읽음 여부로 전체 목록 조회 | `ADMIN` |
| POST | `/internal/notifications/events` | 이벤트 접수. 성공 시 202 반환 | 허용된 발신 서비스 |

사용자 JWT의 `sub`를 수신자 사번으로 사용한다. 관리자도 타인의 알림을 읽음 처리하면 404를 받는다. 이벤트와 인앱 전달 기록은 한 트랜잭션에 저장한다. 같은 수신자에게 같은 `eventId`와 내용을 다시 보내면 기존 접수 결과를 반환하고, 내용이 달라지면 409를 반환한다.

개발 서버에서 구매와 재고 서비스는 내부망의 `erp-notification:8086`으로 이벤트를 보낸다. 직원용 API는 Gateway를 통해 사용한다. [통합 Swagger](https://cog-erp.duckdns.org/swagger-ui/index.html)

## 로컬 실행과 Swagger

JDK 25와 PostgreSQL을 사용한다. 외부 요청은 Gateway에서 액세스 토큰 검증을 거친다. 서비스는 Gateway 또는 구성된 내부 서비스의 TCP 연결을 신뢰하고 원본 ACCESS 토큰의 사번과 역할로 업무 권한을 판단한다. 서비스 자체에는 JWT 서명 키가 필요하지 않다.

`GATEWAY_PEER`의 기본값은 `gateway`이고, 직접 호출을 허용하는 `TRUSTED_SERVICE_PEERS`의 기본값은 `erp-procurement,erp-inventory`이다. 빈 목록이면 Gateway만 허용한다. 허용된 호출 서비스는 이미 인증된 요청의 토큰만 전달해야 한다. 로컬에서 Gateway와 서비스를 같은 호스트에서 실행할 때만 Gateway 주소를 `127.0.0.1`로 설정한다.

```sh
docker compose up -d
./gradlew test
GATEWAY_PEER=127.0.0.1 ./gradlew bootRun
```

Auth의 `POST /api/auth/login` 응답에서 `accessToken`을 복사해 [로컬 Swagger](http://localhost:8080/swagger-ui/index.html)의 **Authorize**에 입력한다. Gateway가 서명·만료를 검증한다. 도메인 서비스는 전달된 사번과 역할을 사용한다.

내부 이벤트 접수는 `NOTIFICATION_PUBLISHER` 역할과 `NOTIFICATION_PUBLISHERS`에 등록된 주체가 모두 필요하다. 직원 로그인 토큰은 사용할 수 없다.

## API 응답 형식

성공 시 기존 응답은 `data`에 들어간다. 목록은 `data.content`와 같은 객체 안의 페이지 정보로 읽는다.

```json
{"success":true,"data":{"content":[],"page":0,"size":20,"totalElements":0,"totalPages":0},"error":null}
```

실패 시 HTTP 상태 코드를 유지하며 오류는 `error.code`와 `error.message`로 읽는다.

```json
{"success":false,"data":null,"error":{"code":"UNAUTHORIZED","message":"유효한 액세스 토큰이 필요합니다."}}
```

## 구매 발주 확정 알림 연동 검증

격리된 로컬 DB에 테스트용 DRAFT 발주를 만든 뒤 `python3 scripts/check-confirmed-order.py 발주번호`를 실행한다. 스크립트는 해당 발주를 실제로 확정한다. 환경 변수 `BUYER_TOKEN`은 확정 권한이 있는 직원, `RECIPIENT_TOKEN`은 발주 작성자, `PUBLISHER_TOKEN`은 발신 허용 목록에 있는 구매 서비스의 ACCESS 토큰을 사용한다. 구매와 알림 주소는 `PROCUREMENT_URL`, `NOTIFICATION_URL`로 지정할 수 있다.

스크립트는 저장된 확정 시각을 읽어 같은 이벤트를 두 번 전송한 뒤 작성자의 알림함에서 해당 발주 알림을 센다. 이 검증에서는 발주 작성자를 수신자로 정했다. 구매 측 자동 발행은 별도다. 구매 측은 확정과 같은 트랜잭션에 발송할 이벤트를 기록하고, 커밋 후 내부 접수 API로 전송한다. 재시도할 때는 최초의 이벤트 ID(`PO_CONFIRMED:<발주번호>`), 수신자, 확정 시각(오프셋 포함, 마이크로초 정밀도)을 유지한다. 알림 장애로 이미 확정한 발주가 취소되어서는 안 된다.

내부 발신자는 개발 Compose에서 `http://erp-notification:8086/internal/notifications/events`로 직접 호출할 수 있다. 직접 발신용 서비스 토큰의 `sub`는 호출 서비스의 등록된 DNS 이름(예: `erp-procurement`)과 일치해야 한다. 기존 Gateway 내부 경로도 지원한다. Notification은 `NOTIFICATION_PUBLISHER` 역할과 `NOTIFICATION_PUBLISHERS` 발신자 목록을 모두 확인한다. 허용 목록은 토큰을 발급하지 않는다.
