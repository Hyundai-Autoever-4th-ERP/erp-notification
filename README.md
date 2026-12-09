# 현대파츠 ERP · 알림

구매·판매·재고 서비스에서 받은 업무 이벤트를 직원별 인앱 알림으로 저장한다. 직원은 자신의 알림을 조회하고 읽음 처리할 수 있고, 관리자는 수신자와 이벤트 종류별로 전체 알림을 조회할 수 있다.

## API

| 메서드 | 경로 | 기능 | 권한 |
| --- | --- | --- | --- |
| GET | `/api/v1/notifications` | 내 알림 목록. `read`로 읽음 여부 필터 | 로그인 사용자 |
| PATCH | `/api/v1/notifications/{id}/read` | 최초 읽음 시각 기록. 다시 호출해도 같은 시각 반환 | 수신자 본인 |
| GET | `/api/v1/notifications/admin` | 사번·이벤트 종류·읽음 여부로 전체 목록 조회 | `ADMIN` |
| POST | `/internal/notifications/events` | 이벤트 접수. 성공 시 202 반환 | 허용된 발신 서비스 |

사용자 JWT의 `sub`를 수신자 사번으로 사용한다. 관리자도 타인의 알림을 읽음 처리하면 404를 받는다. 이벤트와 인앱 전달 기록은 한 트랜잭션에 저장한다. 같은 수신자에게 같은 `eventId`와 내용을 다시 보내면 기존 접수 결과를 반환하고, 내용이 달라지면 409를 반환한다.

## 로컬 실행과 Swagger

JDK 25와 PostgreSQL을 사용한다. 서비스는 요청의 Bearer 토큰을 Gateway에 전달하고, 검증된 사용자와 역할로 업무 권한을 판단한다. 로컬 Gateway의 기본 검증 주소는 `http://127.0.0.1:8080/internal/access-identity`이며 컨테이너에서는 `GATEWAY_IDENTITY_URL`로 내부 주소를 설정한다. 서비스 자체에는 JWT 서명 키가 필요하지 않다.

```sh
docker compose up -d
./gradlew test
./gradlew bootRun
```

Auth의 `POST /api/auth/login` 응답에서 `accessToken`을 복사해 [로컬 Swagger](http://localhost:8086/swagger-ui/index.html)의 **Authorize**에 입력한다. 서명, 만료 시각, `tokenType=ACCESS`와 사번(`sub`)을 검사한다.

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
