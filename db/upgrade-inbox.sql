-- 기존 알림 DB 전용. psql -v ON_ERROR_STOP=1 -f db/upgrade-inbox.sql 로 단독 실행한다.
-- 동시 인덱스 생성은 트랜잭션 밖에서 수행한다.
CREATE INDEX CONCURRENTLY IF NOT EXISTS notifications_admin_order
    ON notifications (created_at DESC, id DESC);

BEGIN;
SET LOCAL lock_timeout = '3s';
-- 이전 슬롯의 함수가 실행돼도 변경 번호와 시각은 함께 갱신한다. 기존 행은 시각을 추정하지 않는다.
ALTER TABLE notification_inbox_versions ADD COLUMN IF NOT EXISTS changed_at TIMESTAMPTZ;

CREATE OR REPLACE FUNCTION stamp_inbox_change() RETURNS TRIGGER
LANGUAGE plpgsql AS '
BEGIN
    NEW.changed_at := clock_timestamp();
    RETURN NEW;
END;
';

CREATE OR REPLACE TRIGGER inbox_change_time
    BEFORE INSERT OR UPDATE OF version ON notification_inbox_versions
    FOR EACH ROW EXECUTE FUNCTION stamp_inbox_change();
COMMIT;
