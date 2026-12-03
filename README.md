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

JDK 25와 PostgreSQL을 사용한다. 로컬 Auth와 같은 `JWT_SECRET`을 실행 환경에 설정한 뒤 앱을 시작한다. 키는 UTF-8 기준 32바이트 이상이어야 한다. 테스트는 전용 키를 사용한다.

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
