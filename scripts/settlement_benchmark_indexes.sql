BEGIN;

DO $$
BEGIN
    IF current_database() <> 'settlement_benchmark' OR current_user <> 'benchmark' THEN
        RAISE EXCEPTION 'Run the benchmark index setup against the settlement benchmark database.';
    END IF;
END $$;

DROP INDEX public.idx_settlement_targets_batch_cursor;
DROP INDEX public.idx_stc_month_seller_fee_rate;
DROP INDEX IF EXISTS public.idx_stc_settlement_id;

\if :partial_target
-- Job 1이 읽을 수 있는 상태만 담아 타입, 마감 시각, 정렬을 한 인덱스로 지원한다.
CREATE INDEX idx_settlement_targets_pending_cursor
    ON public.settlement_targets (target_type, occurred_at, id)
    WHERE calculation_status IN ('PENDING', 'ON_HOLD');
\elif :optimized
-- Reader의 타입·발생 시각 조건과 정렬을 지원하면서 상태 변경 컬럼을 제외한다.
CREATE INDEX idx_settlement_targets_type_occurred_id
    ON public.settlement_targets (target_type, occurred_at, id);
\else
-- 조회 요구마다 별도로 인덱스를 둔 기준 구성이다.
CREATE INDEX idx_settlement_targets_status
    ON public.settlement_targets (calculation_status);
CREATE INDEX idx_settlement_targets_occurred_id
    ON public.settlement_targets (occurred_at, id);
\endif

\if :consolidated
-- 전환 전 생성된 미연결 계산을 Job 1에서 탐색할 때 사용한다.
CREATE INDEX idx_stc_unlinked_month
    ON public.settlement_target_calculations (settlement_month)
    INCLUDE (seller_id, calculated_at)
    WHERE settlement_id IS NULL;

-- Job 2의 정산 ID별 집계와 판매자 상세 조회에서 사용한다.
CREATE INDEX idx_stc_settlement_seller_month
    ON public.settlement_target_calculations (settlement_id, seller_id, settlement_month);
\else
-- Job 1의 미연결 계산 탐색과 발생월 조회를 지원한다.
CREATE INDEX idx_stc_month ON public.settlement_target_calculations (settlement_month);

\if :optimized
-- 판매자별 연결과 이미 연결된 정산의 조회를 지원한다.
CREATE INDEX idx_stc_seller_month
    ON public.settlement_target_calculations (seller_id, settlement_month);
CREATE INDEX idx_stc_linked_settlement
    ON public.settlement_target_calculations (settlement_id)
    WHERE settlement_id IS NOT NULL;
\else
CREATE INDEX idx_stc_seller ON public.settlement_target_calculations (seller_id);
CREATE INDEX idx_stc_settlement ON public.settlement_target_calculations (settlement_id);
\endif
\endif

COMMIT;
