# 알림함 이어보기와 실시간 동기화

## 안 읽은 알림이 중간에 사라지는 경우

미읽음 알림 C·B·A 중 첫 화면에 C와 B를 보여 준 뒤 B를 읽으면 남은 목록은 C·A다. 두 번째 페이지가 앞의 두 건을 건너뛰면 A까지 빠진다. **이어서 볼 때는 직전 응답의 `data.nextCursor`를 사용한다.**

1. `GET /api/v1/notifications?read=false&size=2`로 첫 두 건을 받는다.
2. B를 읽어도 첫 응답의 `nextCursor`는 보관한다. 값이 `"72"`라면 `GET /api/v1/notifications?read=false&size=2&cursor=72`로 이어서 읽는다.
3. `nextCursor`가 `null`이면 마지막이다. 새 알림을 보거나 필터를 바꾸면 처음부터 다시 조회한다.

서버는 기준 알림이 이미 읽혔어도 수신자가 맞는지 확인하고, 그 시각과 ID보다 앞서 생성된 행부터 조회한다. 시각이 같은 알림은 ID가 큰 순서로 표시한다. 존재하지 않거나 다른 직원의 커서는 400으로 응답한다. 전체 알림을 조회할 수 있는 관리자는 `GET /api/v1/notifications/admin`에도 같은 방식으로 커서를 쓸 수 있다.

기존 `page`·`size` 조회도 지원한다. 커서를 보내면 `page`는 생략하거나 0으로 둔다. `totalElements`와 `totalPages`는 현재 필터를 만족하는 전체 목록 기준이다. 이어보기의 종료 여부는 `nextCursor`로 판단한다.

## 새 알림이 생기거나 다른 기기에서 읽었을 때

Gateway를 통해 로그인한 직원의 액세스 토큰으로 `GET /api/v1/notifications/stream`을 호출한다. 관리자가 연결해도 자신의 변경 신호만 받는다.

```sh
curl --no-buffer -H "Authorization: Bearer $ACCESS_TOKEN" \
  -H 'Accept: text/event-stream' "$GATEWAY_URL/api/v1/notifications/stream"
```

| 수신한 SSE 이벤트 | 클라이언트 동작 |
| --- | --- |
| `ready` | 연결하거나 재연결할 때 인증된 목록 API로 최신 상태를 읽는다. |
| `changed` | 같은 방식으로 목록과 미읽음 건수를 갱신한다. 한 신호에 여러 변경이 포함될 수 있다. |
| `:keepalive` 주석 | 화면을 갱신하지 않는다. 서버가 연결 상태를 확인할 때 보낸다. |

두 이벤트의 `data`는 항상 `sync`다. 사번, 알림 내용, 발주번호는 전송하지 않는다. 웹에서는 `Authorization` 헤더가 지원되는 `fetch` 스트림을 사용하고 토큰을 URL에 넣지 않는다. 화면이 닫히거나 로그아웃하면 연결을 끊는다.

- 서버는 토큰 만료와 설정된 연결 시간(기본 25초) 중 먼저 도달한 시점에 연결을 닫는다. 화면을 계속 보고 있다면 최신 액세스 토큰으로 다시 연결한다. 실패 시 재시도 간격을 늘린다.
- 새 요청에서 Gateway가 인증과 정지 여부를 다시 확인한다. 401이면 인증을 갱신하고, 계정 정지 403이면 스트림과 재시도를 중단한다. 기존 연결에서는 종료 전까지 내용 없는 변경 신호를 받을 수 있다.
- 연결이 끊긴 동안의 개별 신호는 저장하지 않는다. 재연결 시 `ready`가 오면 목록 전체를 다시 동기화한다. 목록을 읽는 동안 추가 신호가 들어오면 조회가 끝난 뒤 한 번 더 갱신한다.

[DB 트리거](../src/main/resources/schema.sql)는 신규 알림이나 읽음 시각 변경과 같은 트랜잭션에서 수신자별 버전을 올린다. 이벤트 재전송, 반복 읽음, 트랜잭션 취소는 버전을 바꾸지 않는다. 각 [서비스 슬롯](../src/main/java/erp/notification/service/NotificationStreams.java)은 연결된 직원들의 버전만 약 1초 간격으로 한 번에 확인한다. 한쪽 슬롯에서 저장한 변경도 다른 슬롯에서 확인할 수 있다. 첫 배포 때는 두 슬롯이 같은 DB를 사용하고 테이블과 트리거 생성 권한이 있는지 확인한다.

동일한 알림을 여러 기기에서 읽으면 처음 요청만 `read_at`을 갱신한다. 나머지는 같은 사번과 알림 ID로 저장된 시각을 다시 조회한다. 다른 직원의 알림은 읽음 여부와 관계없이 404를 반환한다.

## 실시간 전송 지표

알림함에 저장된 뒤 화면 갱신이 늦다면 연결 수, 서버의 변경 조회, 신호 전송을 차례로 확인한다.

| Prometheus 지표 | 확인할 내용 |
| --- | --- |
| `erp_sse_active` | 현재 연결 수. 연결이 없으면 변경 조회도 멈춘다. |
| `erp_sse_poll_last_success_timestamp_seconds` | 연결된 직원들의 변경 번호를 마지막으로 조회한 시각(유닉스 초). 기동 후 첫 성공 전에는 0이다. |
| `erp_sse_poll_failures_total` | 주기적인 DB 조회가 실패한 횟수. 한 번에 여러 직원의 조회가 실패해도 한 번으로 센다. |
| `erp_sse_changed_total` | 연결별 `changed` 전송 시도 결과. `result`가 `success`이면 서버 전송 호출이 끝났고, `failure`이면 쓰기 도중 오류가 발생했다. |
| `erp_sse_change_delay_seconds_bucket` | DB가 변경 번호를 갱신한 시각부터 서버가 `changed`를 보낼 때까지 걸린 시간의 분포. 단위는 초다. |

지연 시간에는 트랜잭션이 끝날 때까지의 대기와 변경 조회 주기, 전송 대기가 포함된다. 한 번에 여러 변경을 감지하면 **가장 최근 변경 시각**을 사용한다. 변경 시각이 없거나 DB와 서버의 시계 차이로 지연이 음수가 되면 시간 집계에서 제외한다. 전송에 성공해도 브라우저의 수신과 목록 갱신은 화면에서 별도로 확인한다.

## 기존 DB 적용 순서

1. 두 슬롯이 사용하는 알림 DB에 접속해 [변경 스크립트](../db/upgrade-inbox.sql)를 `psql -v ON_ERROR_STOP=1 -f db/upgrade-inbox.sql`로 실행한다. `CREATE INDEX CONCURRENTLY`는 트랜잭션 밖에서 실행해야 하므로 파일 전체를 `BEGIN`으로 감싸지 않는다.
2. 아래 쿼리에서 인덱스와 트리거가 모두 준비됐는지 확인한 뒤 새 슬롯을 배포한다. 기존 직원의 `changed_at`은 다음 변경까지 `NULL`로 유지한다.
3. 새 알림이 들어오거나 처음 읽었을 때 변경 신호가 오는지 확인한다. 이전 슬롯으로 되돌려도 추가한 열과 트리거는 유지한다.

```sql
SELECT indisready, indisvalid
FROM pg_index WHERE indexrelid = 'notifications_admin_order'::regclass;

SELECT tgname, tgenabled
FROM pg_trigger WHERE tgrelid = 'notification_inbox_versions'::regclass
  AND tgname = 'inbox_change_time';
```

첫 쿼리는 두 값 모두 `true`, 두 번째는 `inbox_change_time` 한 행과 `O`가 나와야 한다.

## 이벤트 발신과 요청 추적

발신 서비스는 `POST /internal/notifications/events`에 최초 `eventId`와 시각을 유지해 재시도한다. `occurredAt`에는 `2026-12-15T12:00:00.123456+09:00`처럼 UTC 오프셋을 포함한다. 같은 시각을 나타내는 `2026-12-15T03:00:00.123456Z`도 같은 이벤트로 판정한다. 마이크로초보다 작은 단위가 남으면 400, 같은 수신자·이벤트 ID에서 발생 시각 등 내용이 달라지면 409다.

요청에 소문자 16진수 32자로 된 `X-Request-Id`가 하나 있으면 그 값을 응답 헤더와 로그의 `requestId`에 남긴다. 누락·중복·형식 오류면 새 ID를 발급한다. 로그에는 HTTP 메서드, 경로 패턴, 상태 코드와 처리 시간을 기록한다. 토큰과 쿼리 문자열은 제외한다. 스트림의 처리 시간은 최초 요청 처리 기준이다.

## PostgreSQL 인덱스 전후 비교

로컬 Docker의 PostgreSQL 17.12에서 임시 테이블에 직원 250명, 각 400건, 총 10만 건을 만들었다. 한 직원의 미읽음은 40건이다. 각 SQL을 한 번 예열하고 `EXPLAIN (ANALYZE, BUFFERS, TIMING OFF)`로 잰 5회 실행 시간의 중앙값을 비교했다. 화면에 20건을 보여 주고 다음 커서가 있는지 확인하기 위해 최대 21건을 읽는다.

| 한 직원의 조회 | 기존 기본키·중복 방지 제약 | 수신자·시각·ID 인덱스 추가 후 | 실행 계획 변화 |
| --- | ---: | ---: | --- |
| 최신 21건 | 7.844ms | 0.013ms | 전체 스캔 후 정렬 → 수신자별 인덱스 스캔 |
| 미읽음 최신 21건 | 8.736ms | 0.015ms | 전체 스캔 후 정렬 → 미읽음 부분 인덱스 스캔 |
| 미읽음 건수 | 9.109ms | 0.015ms | 전체 스캔 → 미읽음 인덱스로 40행 조회 후 집계 |

미읽음 목록은 기존에 99,960행을 걸러 내고 40행을 정렬했다. 인덱스를 추가한 뒤에는 정렬된 순서대로 21행을 읽고 멈췄다. 임시 테이블에서 측정한 개별 SQL 결과다. 커서 기준 행 조회, 네트워크 왕복, 쓰기 비용과 전체 HTTP 응답 시간은 측정 범위에서 제외했다.

관리자가 사번을 지정하지 않고 전체 알림을 조회하면 직원별 인덱스로 최신순을 정렬할 수 없다. 같은 조건의 임시 테이블에서 `(created_at DESC, id DESC)` 인덱스를 추가하자 전체 10만 행을 읽고 정렬하던 쿼리가 최신 21행만 읽었다. 목록 SQL 중앙값은 12.393ms에서 0.010ms로 줄었다. 전체 건수 조회에는 별도로 6.804ms가 걸렸다.

[검증 테스트](../src/test/java/erp/notification/service/NotificationInboxTest.java)와 [비교 스크립트](../scripts/benchmark-inbox.sql)는 새 로컬 테스트 DB에서 아래 순서로 실행할 수 있다. 비교 스크립트는 임시 테이블만 사용하고 종료 시 롤백한다.

```sh
docker compose up -d --wait
./gradlew clean build
docker compose exec -T postgres psql -X -U noti_app -d noti_db < scripts/benchmark-inbox.sql
```
