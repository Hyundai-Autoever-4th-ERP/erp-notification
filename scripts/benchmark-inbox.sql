\set ON_ERROR_STOP on
-- 격리된 PostgreSQL에서 psql로 실행한다. 모든 데이터와 인덱스는 임시 테이블에만 생성한다.
BEGIN;
CREATE TEMP TABLE bench_notifications (
    LIKE notifications INCLUDING IDENTITY,
    PRIMARY KEY (id),
    UNIQUE (event_id, recipient_employee_number)
) ON COMMIT DROP;

INSERT INTO bench_notifications (event_id, recipient_employee_number, event_type, summary, body,
                                 source_type, source_reference, created_at, read_at)
SELECT 'evt-' || i, 'emp-' || (i % 250), 'PO_CONFIRMED', '발주 확정', 'PO-' || i || ' 발주 확정',
       'PO', 'PO-' || i, timestamp '2026-12-01' + i * interval '1 second',
       CASE WHEN (i / 250) % 10 <> 0 THEN timestamp '2026-12-10' END
FROM generate_series(0, 99999) AS i;
ANALYZE bench_notifications;

CREATE FUNCTION pg_temp.measure_inbox(label text, query_text text)
RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    measured json;
    timings numeric[] := '{}';
    line text;
BEGIN
    FOR run IN 0..5 LOOP
        EXECUTE 'EXPLAIN (ANALYZE, BUFFERS, TIMING OFF, FORMAT JSON) ' || query_text INTO measured;
        IF run > 0 THEN
            timings := array_append(timings, (measured -> 0 ->> 'Execution Time')::numeric);
        END IF;
    END LOOP;
    RAISE NOTICE '% ms % median %', label, timings,
        (SELECT percentile_disc(0.5) WITHIN GROUP (ORDER BY n) FROM unnest(timings) AS n);
    FOR line IN EXECUTE 'EXPLAIN (ANALYZE, BUFFERS, TIMING OFF) ' || query_text LOOP
        RAISE NOTICE '%', line;
    END LOOP;
END
$$;

CREATE TEMP VIEW inbox_queries AS
SELECT * FROM (VALUES
    ('all', $$SELECT * FROM bench_notifications WHERE recipient_employee_number = 'emp-3'
              ORDER BY created_at DESC, id DESC LIMIT 21$$),
    ('unread', $$SELECT * FROM bench_notifications WHERE recipient_employee_number = 'emp-3'
                  AND read_at IS NULL ORDER BY created_at DESC, id DESC LIMIT 21$$),
    ('count-unread', $$SELECT count(*) FROM bench_notifications WHERE recipient_employee_number = 'emp-3'
                        AND read_at IS NULL$$)
) query(label, statement);

SELECT pg_temp.measure_inbox('before-' || label, statement) FROM inbox_queries;

CREATE INDEX bench_inbox_order ON bench_notifications (recipient_employee_number, created_at DESC, id DESC);
CREATE INDEX bench_unread_order ON bench_notifications (recipient_employee_number, created_at DESC, id DESC)
    WHERE read_at IS NULL;
ANALYZE bench_notifications;
SELECT pg_temp.measure_inbox('after-' || label, statement) FROM inbox_queries;
-- 관리자 전체 조회는 사번 필터가 없으므로 앞의 두 인덱스만으로 최신순을 보장할 수 없다.
SELECT pg_temp.measure_inbox('before-admin', 'SELECT * FROM bench_notifications ORDER BY created_at DESC, id DESC LIMIT 21');
CREATE INDEX bench_admin_order ON bench_notifications (created_at DESC, id DESC);
SELECT pg_temp.measure_inbox('after-admin', 'SELECT * FROM bench_notifications ORDER BY created_at DESC, id DESC LIMIT 21');
SELECT pg_temp.measure_inbox('count-admin', 'SELECT count(*) FROM bench_notifications');
ROLLBACK;
