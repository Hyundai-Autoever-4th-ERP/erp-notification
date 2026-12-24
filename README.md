# 현대파츠 ERP · 알림

## 서비스 소개

현대파츠 ERP에서 주문이 승인되거나 재고가 안전재고 아래로 내려가면 담당자의 알림함에 기록합니다. 직원이 화면을 열어 둔 동안에는 새 알림이나 읽음 상태의 변화를 실시간으로 알려 줍니다.

[ERP 화면](https://erp-frontend-pi-gray.vercel.app) · [통합 Swagger](https://cog-erp.duckdns.org/swagger-ui/index.html) · [알림 API 명세](https://cog-erp.duckdns.org/docs/notification) · [인프라 위키](https://github.com/Hyundai-Autoever-4th-ERP/infra/wiki)

[작업별 파일 위치](#작업별-파일-위치) · [API 사용 방법](#api와-실시간-알림-사용-방법) · [성능 비교](#알림-성능과-검증-결과) · [로컬 실행](#로컬-개발-환경) · [장애 확인](#모니터링과-장애-대응)

## 작업별 파일 위치

| 작업 | 구현 | 검증 |
| --- | --- | --- |
| 알림 API와 응답 형식 확인 | [컨트롤러](src/main/java/erp/notification/controller/NotificationController.java) · [Swagger 명세](src/main/java/erp/notification/controller/docs/NotificationApi.java) | [응답 형식과 접근 권한](src/test/java/erp/notification/controller/NotificationResponseFormatTest.java) |
| 이벤트 접수와 중복 방지 | [알림 서비스](src/main/java/erp/notification/service/NotificationService.java) | [재전송과 읽음 처리](src/test/java/erp/notification/service/NotificationServiceTest.java) · [구매 발주 확정 시나리오](scripts/check-confirmed-order.py) |
| 알림 목록 조회와 이어보기 | [조회 쿼리](src/main/java/erp/notification/repository/NotificationRepository.java) | [알림함 통합 테스트](src/test/java/erp/notification/service/NotificationInboxTest.java) · [조회 성능 비교](scripts/benchmark-inbox.sql) |
| 실시간 알림 연결 | [SSE 연결과 변경 신호](src/main/java/erp/notification/service/NotificationStreams.java) | [연결 유지 시간과 신호 분산](src/test/java/erp/notification/service/StreamLifetimeTest.java) · [전송 지표](src/test/java/erp/notification/service/NotificationStreamMetricsTest.java) |

## 주요 기능과 수신 대상

직원은 본인 알림을 조회하고 읽음 처리할 수 있습니다. `ADMIN`은 관리자 목록에서 모든 직원의 알림을 조회할 수 있습니다. 실시간 연결과 읽음 처리는 관리자도 본인 알림에만 적용됩니다.

| 업무 | 이벤트 | 수신자 |
| --- | --- | --- |
| 지점 주문 요청 | `SO_REQUESTED` | 활성 상태인 본사 관리자(`HQ_MANAGER`) |
| 본사 승인·반려 | `SO_APPROVED`, `SO_REJECTED` | 주문 요청자 |
| 본사 출고·지점 도착 | `SO_SHIPPED`, `SO_ARRIVED` | 주문 요청자 |
| 구매 발주 확정 | `PO_CONFIRMED` | 발주 작성자 |
| 구매 입고 완료 | `PO_RECEIVED` | 활성 상태인 본사 직원(`HQ_STAFF`) |
| 안전재고 미만으로 전환 | `STOCK_LOW` | 활성 상태인 본사 직원(`HQ_STAFF`) |

[이벤트 종류와 알림 문구](src/main/java/erp/notification/domain/EventType.java) · [수신자 선정과 전송 설정](https://github.com/Hyundai-Autoever-4th-ERP/infra/blob/main/outbox/README.md)

## 서비스 연동 구조

```mermaid
flowchart TD
    domain["판매 · 구매 · 재고"] -->|"업무 변경 시 이벤트 기록"| outbox[("각 서비스 DB의 Outbox")]
    outbox --> relay["서비스별 알림 전송기"]
    relay -->|"수신자별 전송 · 내부망"| router["내부 Nginx"]
    router --> notify["Notification · 알림"]
    notify --> db[("PostgreSQL · 직원별 알림함")]
    web["ERP 화면"] -->|"목록 조회 · 읽음 처리"| gw["API Gateway"]
    gw --> router
    notify -.->|"Gateway를 거쳐 변경 신호 전달"| web
```

1. 주문 상태나 재고가 바뀌면 DB 트리거가 같은 트랜잭션에서 발송할 이벤트를 `notification_outbox`에 남깁니다. 업무가 롤백되면 이벤트도 취소됩니다.
2. 서비스별 전송기가 첫 발송 전에 수신자 사번을 확정합니다. 한 이벤트를 여러 명에게 보낼 때는 최대 4명씩 동시에 전송합니다.
3. 알림 서비스가 직원별로 알림을 저장합니다. 전송기는 모든 수신자의 접수 응답을 확인하면 발송 상태를 `SENT`로 바꿉니다.
4. 화면에서는 실시간 변경 신호를 받으면 목록을 다시 조회합니다. 직원이 실제로 읽었는지는 알림함의 읽음 상태로 확인합니다.

## 재시도와 중복 방지

응답이 끊기면 전송기는 처음 보낸 수신자와 발생 시각, 이벤트 ID를 유지한 채 다시 보냅니다. 알림 서비스는 **이벤트 ID와 수신자 사번의 조합**으로 중복을 확인합니다. 같은 주문에 대한 요청 알림과 승인 알림은 각각 저장합니다.

| 수신한 요청 | 접수 결과 |
| --- | --- |
| 해당 직원에게 처음 도착한 이벤트 | `202`로 응답하고 알림 한 건을 저장합니다. |
| 같은 이벤트를 같은 직원에게 동일한 내용으로 재전송 | `202`로 응답합니다. 기존 읽음 상태를 유지하고 새 알림을 만들지 않습니다. |
| 발신 권한 검사를 통과했지만 같은 키로 이벤트 종류·원본 정보·발생 시각 중 하나를 변경 | `409`로 응답합니다. 원래 발송 기록과 대조합니다. |

전송에 실패하면 `RETRY`로 전환하고 2초부터 최대 300초까지 간격을 늘립니다. 최초 전송을 포함해 10번째 시도도 실패하면 `FAILED`로 남기고 자동 재시도를 멈춥니다. 처리 중 전송기가 멈추면 90초 뒤 전송기가 해당 `PROCESSING` 건을 다시 가져갈 수 있습니다. [알림 재전송과 수동 복구](https://github.com/Hyundai-Autoever-4th-ERP/infra/wiki/notification-retry)

<details>
<summary>내부 이벤트 접수 API와 발신 서비스 인증</summary>

전송기는 발신 서비스별 내부망에서 `POST http://erp-notification:8086/internal/notifications/events`를 호출합니다. Gateway에 공개하지 않는 경로입니다.

| 발신자 | 원본 종류 | 서명 키 환경변수 |
| --- | --- | --- |
| `erp-sales` | `SO` | `NOTIFICATION_SALES_KEY` |
| `erp-procurement` | `PO` | `NOTIFICATION_PROCUREMENT_KEY` |
| `erp-inventory` | `STOCK` | `NOTIFICATION_INVENTORY_KEY` |

`TRUSTED_SERVICE_PEERS`와 `NOTIFICATION_PUBLISHERS`에 발신자를 등록합니다. 발신자마다 32자 이상의 독립된 키를 사용합니다. 전송기는 HS256으로 서명한 Bearer 토큰을 발급합니다. `sub`는 발신자 이름, `aud`는 `erp-notification`, `role`은 `NOTIFICATION_PUBLISHER`, `tokenType`은 `ACCESS`입니다. 전송기는 유효 시간을 60초로 설정하고 알림 서비스는 남은 시간이 90초를 넘는 토큰을 거부합니다.

구매 발주 확정 예시입니다. `occurredAt`은 UTC 오프셋을 포함하고 소수점 아래 최대 6자리까지 보냅니다.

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

전송기는 HTTP `202`, `success=true`, `data.accepted=true`와 요청·응답의 `eventId` 일치를 모두 확인합니다. 발신 서비스가 해당 이벤트나 원본 종류를 보낼 권한이 없으면 `403`입니다. [전송기 구현](https://github.com/Hyundai-Autoever-4th-ERP/infra/blob/main/outbox/relay.py)

</details>

## API와 실시간 알림 사용 방법

[통합 Swagger](https://cog-erp.duckdns.org/swagger-ui/index.html)에서 Auth의 `POST /api/auth/login`을 실행합니다. 응답의 `data.accessToken`을 알림 명세의 **Authorize**에 입력합니다. 수신 결과를 볼 때는 해당 수신자의 계정으로 로그인합니다.

직원 요청의 공개 경로는 `/api/notifications`입니다. Gateway가 서비스 경로인 `/api/v1/notifications`로 변환합니다. 기존 클라이언트의 `/api/v1/notifications` 요청도 지원합니다.

| 작업 | 메서드와 공개 경로 | 확인할 내용 |
| --- | --- | --- |
| 내 알림 | `GET /api/notifications` | `read=false`로 안 읽은 알림만 조회합니다. |
| 읽음 처리 | `PATCH /api/notifications/{id}/read` | 여러 기기에서 동시에 읽어도 처음 읽은 시각만 기록합니다. 다른 직원의 알림 ID는 `404`입니다. |
| 실시간 연결 | `GET /api/notifications/stream` | 본인 알림함의 변경 신호를 받습니다. |
| 관리자 조회 | `GET /api/notifications/admin` | 수신자 사번(`recipientEmployeeNumber`), 이벤트 종류(`type`), 읽음 여부(`read`)로 조회합니다. |

### 안 읽은 알림 이어보기

목록은 `data.content`에 발생 시각이 최신인 순으로 담깁니다. 같은 시각이면 ID가 큰 알림부터 표시합니다. `page`는 0부터 시작하며 `size` 기본값은 20, 최댓값은 100입니다.

1. `GET /api/notifications?read=false&size=20`으로 첫 목록을 받고 `data.nextCursor`를 보관합니다.
2. 화면에서 알림을 읽으면 미읽음 목록이 줄어듭니다. 다음 페이지에서 건너뛰는 항목이 없도록 기존 필터를 유지하고 `cursor`에 보관한 값을 넣습니다. `page`는 생략하거나 0으로 둡니다.
3. `nextCursor`가 `null`이면 마지막입니다. 필터를 바꾸거나 최신 알림을 보려면 처음부터 다시 조회합니다.

### 실시간 연결과 재접속

서버 전송 이벤트(SSE)는 알림함의 변경을 알려 줍니다. 개발 서버에서 발급받은 액세스 토큰을 `ACCESS_TOKEN`에 설정하고 다음 명령으로 신호를 확인합니다.

```sh
curl --no-buffer -H "Authorization: Bearer $ACCESS_TOKEN" \
  -H 'Accept: text/event-stream' \
  https://cog-erp.duckdns.org/api/notifications/stream
```

| 받은 신호 | 화면에서 할 일 |
| --- | --- |
| `ready` | 첫 연결과 재접속 때 최신 목록을 조회합니다. 연결이 끊긴 동안의 신호는 재생되지 않습니다. |
| `changed` | 새 알림이나 읽음 상태가 반영되도록 목록을 다시 조회합니다. |
| `:keepalive` | 연결 유지용 주석이므로 추가 요청을 보내지 않습니다. |

기본 연결 시간은 25초입니다. `NOTIFICATION_STREAM_SECONDS`로 25~120초 사이에서 설정하며 토큰이 먼저 만료되면 연결도 끝납니다. 종료 후에는 유효한 토큰으로 다시 연결합니다. 연결 시간을 늘리기 전에 Gateway가 연결 중에도 계정 정지를 확인하는지 점검합니다. [이어보기와 실시간 동기화 예제](docs/notification-inbox.md)

## 알림 성능과 검증 결과

### 단체 알림 직후 목록 조회가 몰린 이유

40명이 같은 알림을 받는 실험에서 **알림 저장 요청**을 동시에 처리하는 인원을 4명에서 2명, 1명으로 줄여도 최대 40건의 목록 조회가 겹쳤습니다. 저장이 끝난 뒤 각 화면이 같은 시점에 SSE `changed` 신호를 받고 목록을 다시 요청했기 때문입니다.

저장 요청은 최대 4명씩 처리하고 DB 연결 풀은 최대 6개로 유지했습니다. 대신 **저장 후 변경 신호**를 연결 4개씩 10ms 간격으로 나눠 보냈습니다. [신호 분산 구현 PR](https://github.com/Hyundai-Autoever-4th-ERP/erp-notification/pull/30)

| [AWS 250명 재측정](https://github.com/Hyundai-Autoever-4th-ERP/infra/wiki/business-load-test-results#알림-개선-후-aws-250명-재검증) | 분산 전 | 분산 후 |
| --- | ---: | ---: |
| 알림 목록 API p95 | 77.56ms | 32.39ms |
| DB 연결 획득 시간 p95 | 31.40ms | 1.51ms |

알림 목록 응답 시간은 p95 기준 **58.2%** 줄었습니다. 같은 시험에서 전체 업무 API p95는 33.61ms에서 35.53ms로 늘었습니다. 두 회차의 초기 주문 수와 업무량이 달라 전체 업무 API의 변화까지 신호 분산의 영향으로 단정하기 어렵습니다.

<details>
<summary>40개 연결 중 마지막 신호는 얼마나 늦게 보내나요?</summary>

알림 서비스는 1초 간격으로 연결된 직원들의 알림함 변경 여부를 확인합니다. 같은 회차에 변경된 연결이 40개라면 첫 4개는 바로 보내고, 마지막 4개는 90ms 뒤에 보내도록 예약합니다. 실제 도착 시간은 서버와 네트워크 상태에 따라 달라집니다.

81번째 연결부터는 첫 시간대를 다시 사용해 예약 지연을 최대 190ms로 제한합니다. 첫 연결의 `ready`와 연결 유지 신호에는 이 지연을 적용하지 않습니다. [실시간 연결 구현](src/main/java/erp/notification/service/NotificationStreams.java)

</details>

### 연결 유지 시간까지 변경한 최초·최종 버전 비교

2026년 12월 21일 [AWS 교차 검증](https://github.com/Hyundai-Autoever-4th-ERP/infra/wiki/business-load-test-results)에서는 같은 환경에서 최초·최종 버전을 번갈아 세 번씩 실행했습니다. 매회 본사 50명과 지점 200명이 10분간 접속을 유지했습니다. p95는 요청의 95%가 이 시간 안에 끝났다는 뜻입니다. 표에는 각 버전의 세 회차 중앙값을 표시했습니다.

| 측정 항목 | 최초 | 최종 | 감소율 |
| --- | ---: | ---: | ---: |
| 알림 목록 API p95 | 83.95ms | 32.29ms | 61.5% |
| 10분간 알림 목록 조회 횟수 | 12,226건 | 7,462건 | 39.0% |

알림 목록은 전체 업무 API와 별도로 집계했습니다. 최종 시험에서는 실시간 연결 시간을 25초에서 120초로 늘려 재접속에 따른 목록 조회를 줄이고, 단체 알림의 변경 신호를 나눠 보냈습니다. 두 변경을 함께 적용한 결과입니다.

[개발 서버 통합·인수 테스트](https://github.com/Hyundai-Autoever-4th-ERP/infra/wiki/integration-acceptance-test)에서는 발송 기록 14건에 대해 지정한 수신자들의 알림 20건을 확인했습니다. 한 이벤트를 여러 직원에게 보내면 직원별로 알림이 한 건씩 생깁니다. 이 시험에서는 단체 알림 수신자를 자동으로 선정하는 조건까지 검증하지 않았습니다.

## 로컬 개발 환경

JDK 25와 Docker Compose를 사용합니다. `erp-notification` 루트에서 PostgreSQL 17(`localhost:15436`, `noti_db`)을 시작합니다. 테스트에서 데이터를 변경하므로 DB 설정이 로컬을 가리키는지 먼저 확인합니다.

```sh
docker compose up -d
docker compose exec -T postgres pg_isready -h 127.0.0.1 -p 5432 -U noti_app -d noti_db
```

초기화 중이라면 잠시 후 두 번째 명령을 다시 실행합니다. `accepting connections`가 나오면 테스트를 실행하고 알림 서비스를 시작합니다.

```sh
./gradlew test
SERVER_ADDRESS=127.0.0.1 GATEWAY_PEER=127.0.0.1 ./gradlew bootRun
```

다른 터미널에서 `curl -fsS http://127.0.0.1:8086/actuator/health`로 `UP`을 확인합니다. 직원 API를 호출하려면 인증 서비스와 Gateway도 실행합니다.

<details>
<summary>로컬에서 로그인하고 알림 API 호출하기</summary>

Auth와 Gateway를 같은 PC에서 실행하는 예시입니다. 두 서비스의 터미널에 같은 로컬 전용 `JWT_SECRET`(32바이트 이상)을 설정합니다. 키는 한 번만 생성하고 저장소에는 남기지 않습니다.

1. [erp-auth](https://github.com/Hyundai-Autoever-4th-ERP/erp-auth)에서 `docker compose up -d`로 PostgreSQL과 Redis를 띄우고 `./gradlew bootRun`으로 Auth(`8081`)를 실행합니다.
2. [infra](https://github.com/Hyundai-Autoever-4th-ERP/infra) 루트에서 다음 명령으로 Gateway(`8080`)를 실행합니다. 이 예시에서는 알림 서비스가 같은 호스트의 `127.0.0.1`에서 온 직원 요청을 신뢰하므로 Gateway도 호스트에서 실행합니다.

```sh
NOTIFICATION_SERVICE_URL=http://127.0.0.1:8086 ./gradlew :api-gateway:bootRun
```

비밀번호 변경을 마친 로컬 계정으로 `POST http://127.0.0.1:8080/api/auth/login`을 호출합니다. 발급받은 액세스 토큰을 `ACCESS_TOKEN`에 설정한 뒤 아래 요청으로 `data.content`를 확인합니다.

```sh
curl -fsS -H "Authorization: Bearer $ACCESS_TOKEN" \
  "http://127.0.0.1:8080/api/notifications?size=20"
```

</details>

### 개발 서버 배포 확인

기존 DB는 배포 전에 [알림함 변경 스크립트](db/upgrade-inbox.sql)를 실행합니다. 관리자 목록용 인덱스를 만들고 직원별 마지막 변경 시각을 기록합니다. [적용 순서와 확인 방법](docs/notification-inbox.md#기존-db-적용-순서)을 참고합니다.

[서비스 파이프라인](Jenkinsfile)은 배포 대상이 설정된 경우 `main` 빌드 성공 후 개발 서버에 배포합니다. [배포 검사](https://github.com/Hyundai-Autoever-4th-ERP/infra/blob/main/deploy/check-dev-api.sh)에서 알림 API 명세와 목록 조회(`GET /api/notifications?size=1`)를 확인합니다. 실패했다면 재실행 전에 [배포와 복구 절차](https://github.com/Hyundai-Autoever-4th-ERP/infra#배포와-복구)에서 마지막 로그에 해당하는 단계를 찾습니다.

## 모니터링과 장애 대응

주문은 승인됐는데 알림이 보이지 않으면 아래 순서로 확인합니다.

1. [Outbox 현황](https://cog-monitor.duckdns.org/d/erp-outbox)에서 판매 대기·실패 건수를 봅니다. 판매 DB에서는 주문번호와 이벤트 종류 `SO_APPROVED`를 함께 조회합니다. 행이 없다면 주문 상태와 DB 트리거 경고를 확인합니다. 이벤트 기록에 실패해도 업무가 완료될 수 있습니다.
2. `RETRY`나 `FAILED`이면 [전송 상태](https://cog-monitor.duckdns.org/d/erp-delivery)와 전송기 로그에서 실패 원인을 찾습니다. `SENT`이면 이벤트 ID와 요청자 사번으로 알림함 기록을 대조합니다.
3. 목록에는 있는데 화면이 갱신되지 않으면 [변경 조회와 실시간 전송 지표](docs/notification-inbox.md#실시간-전송-지표)를 먼저 봅니다. 이어서 화면에서 `ready`·`changed`를 받고 목록을 다시 조회했는지 확인합니다. 직원 API가 실패했다면 응답의 `X-Request-Id`로 [Gateway 로그](https://cog-monitor.duckdns.org/d/erp-logs)를 검색합니다.

[Grafana에서 승인 알림 추적하기](https://github.com/Hyundai-Autoever-4th-ERP/infra/wiki/grafana-prometheus#예시-3-주문은-승인됐는데-알림이-오지-않는다)

<details>
<summary>내부 Prometheus 수집 설정</summary>

기본 설정에서는 지표 경로가 닫혀 있습니다. 수집 환경에서만 Actuator 노출 목록에 `prometheus`를 추가하고 `ERP_METRICS_KEY`에 32자 이상의 무작위 값을 설정합니다. 수집기는 `GET /actuator/prometheus` 요청의 `X-Metrics-Key` 헤더에 같은 값을 보냅니다. 이 경로는 외부 Gateway에 공개하지 않습니다.

</details>
