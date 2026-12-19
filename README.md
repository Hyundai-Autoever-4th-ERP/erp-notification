# 현대파츠 ERP · 알림

구매 발주 확정이나 안전재고 부족처럼 업무 서비스에서 보낸 이벤트를 직원별 알림함에 저장한다. 직원은 자신의 알림을 조회하고 읽음 처리할 수 있다.

[개발 서버 Swagger](https://cog-erp.duckdns.org/swagger-ui/index.html) · [Notification API 명세](https://cog-erp.duckdns.org/docs/notification)

개발 서버에서 직원 API를 시험하려면 Auth의 `POST /api/auth/login`으로 받은 `accessToken`을 통합 Swagger의 해당 서비스 **Authorize**에 입력한다.

## 직원 알림함

| 메서드와 경로 | 사용 권한 | 동작 |
| --- | --- | --- |
| `GET /api/v1/notifications` | 로그인한 직원 | 내 알림을 조회한다. `read=false`를 넣으면 안 읽은 알림만 반환한다. |
| `GET /api/v1/notifications/stream` | 로그인한 직원 | 본인 알림함의 변경 신호를 서버 전송 이벤트(SSE)로 받는다. |
| `PATCH /api/v1/notifications/{id}/read` | 수신자 본인 | 처음 읽은 시각을 기록한다. 다시 호출해도 최초 시각을 반환한다. 다른 직원의 알림 ID는 404를 반환한다. |
| `GET /api/v1/notifications/admin` | `ADMIN` | 전체 알림을 수신자 사번(`recipientEmployeeNumber`), 이벤트 종류(`type`), 읽음 여부(`read`)로 필터링한다. |

목록은 `data.content`에 담긴다. `page`는 0부터 시작하고 `size`의 기본값은 20, 최댓값은 100이다.

읽음 처리 중에도 다음 알림을 빠뜨리지 않으려면 이전 응답의 `data.nextCursor`를 `cursor`에 넣고 같은 조건으로 조회한다. `page`는 생략하거나 0으로 둔다. `nextCursor`가 `null`이면 마지막이다.

스트림은 최대 25초 동안 알림 내용 없이 `ready`와 `changed` 신호만 보낸다. 신호를 받으면 인증된 목록 API로 최신 상태를 확인한다. 연결이 끝나면 최신 액세스 토큰으로 다시 연결한다. [이어보기와 실시간 동기화 사용법](docs/notification-inbox.md)

## 서비스에서 알림 보내기

판매·구매·재고의 Outbox 전송기는 발신 서비스별 내부 네트워크에서 아래 주소를 호출한다. 개발 서버에서 직원 요청은 Gateway를 통해서만 받는다.

| 발신자 | 허용하는 종류 | 서명 키 환경변수 |
|---|---|---|
| erp-sales | SO 요청·승인·반려·출고·도착 | `NOTIFICATION_SALES_KEY` |
| erp-procurement | PO 확정·입고 | `NOTIFICATION_PROCUREMENT_KEY` |
| erp-inventory | STOCK 안전재고 미만 | `NOTIFICATION_INVENTORY_KEY` |

각 발신자는 `TRUSTED_SERVICE_PEERS`와 `NOTIFICATION_PUBLISHERS`에 등록한다. 전송기는 전용 키로 서명한 HS256 Bearer 토큰을 사용한다. `sub`는 발신자 이름, `aud`는 `erp-notification`, `role`은 `NOTIFICATION_PUBLISHER`, `tokenType`은 `ACCESS`다. 유효 시간은 60초이며 남은 시간이 90초를 초과하거나 키가 32자보다 짧으면 거부한다. 키는 서비스별로 독립적으로 발급한다.

```http
POST http://erp-notification:8086/internal/notifications/events
```

구매 발주가 확정됐을 때 보내는 요청 본문 예시다.

```json
{
  "eventId": "PO_CONFIRMED:PO-1001",
  "type": "PO_CONFIRMED",
  "recipientEmployeeNumber": "HQ001",
  "sourceType": "PO",
  "sourceId": "PO-1001",
  "occurredAt": "2026-12-10T09:00:00+09:00"
}
```

직원 알림함에서 결과를 확인할 때는 이벤트의 수신자 사번으로 로그인한다. 발신 서비스가 받은 202와 직원의 읽음 처리는 서로 다른 단계다.

`occurredAt`은 UTC 오프셋을 포함해 마이크로초 단위까지 보낸다. 접수에 성공하면 **202**를 반환한다. 응답을 받지 못해 재전송할 때는 발생 시각을 포함한 원래 본문을 그대로 보낸다. 같은 `eventId`와 수신자 사번이면 알림은 한 건만 남는다. 이 두 값이 같은데 이벤트 종류·원본 종류·원본 ID·발생 시각이 달라지면 **409**를 반환한다. [지원 이벤트 종류](src/main/java/erp/notification/domain/EventType.java)

## 로컬 실행

JDK 25와 Docker를 사용한다. 아래 명령은 PostgreSQL 17을 띄우고 테스트를 실행한 뒤, 같은 호스트의 로컬 Gateway를 통해 접속할 수 있도록 Notification을 8086 포트에서 시작한다.

```sh
docker compose up -d
./gradlew test
SERVER_ADDRESS=127.0.0.1 GATEWAY_PEER=127.0.0.1 ./gradlew bootRun
```

## 내부 지표 수집

기본 설정에서 Prometheus 수집 경로는 비활성 상태다. 전용 환경에서만 Actuator 노출 목록에 prometheus를 추가하고 32자 이상의 무작위 값으로 `ERP_METRICS_KEY`를 설정한다. 수집기는 `GET /actuator/prometheus`를 호출할 때 `X-Metrics-Key` 헤더에 같은 값을 보낸다. 외부 Gateway에 이 경로를 연결하지 않는다.

실시간 연결은 기본 25초다. `NOTIFICATION_STREAM_SECONDS`로 25~120초 범위에서 조정할 수 있다. 연결 도중 계정 정지를 다시 검사하는 Gateway를 적용한 뒤에만 늘린다. 토큰이 먼저 만료되면 연결도 종료된다.

## 단체 알림과 목록 재조회

알림함의 변경 여부는 1초 간격으로 조회한다. 같은 회차에 여러 연결이 변경되면 `changed` 신호를 네 연결씩 10ms 간격으로 나눠 보낸다. 40개 연결의 마지막 묶음은 90ms 뒤에 보낸다. 80개를 초과하면 같은 시간대를 다시 사용해 예약 지연을 최대 190ms로 제한한다. 실제 도착 시간은 서버와 네트워크 상태에 따라 달라진다.

최초 연결의 `ready`와 연결 유지 신호에는 지연을 적용하지 않는다. 알림은 이미 저장된 상태이며 신호를 보내기 직전에 구독 상태와 만료 시각을 다시 확인한다.
