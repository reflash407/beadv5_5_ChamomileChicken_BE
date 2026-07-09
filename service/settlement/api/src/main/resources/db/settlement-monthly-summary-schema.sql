BEGIN;

-- 기존 월 정산의 등급 기록을 보존하고 새 집계는 해당 값을 생략할 수 있게 한다.
DO $$
DECLARE
    column_name name;
BEGIN
    FOR column_name IN
        SELECT attname
        FROM pg_attribute
        WHERE attrelid = to_regclass('public.settlements')
          AND attname IN ('seller_grade_code', 'seller_grade_policy_id', 'grade_base_amount')
          AND attnotnull AND NOT attisdropped
    LOOP
        EXECUTE format('ALTER TABLE public.settlements ALTER COLUMN %I DROP NOT NULL', column_name);
    END LOOP;
END
$$;

COMMIT;
