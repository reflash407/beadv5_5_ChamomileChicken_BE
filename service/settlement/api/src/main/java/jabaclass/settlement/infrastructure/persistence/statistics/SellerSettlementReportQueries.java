package jabaclass.settlement.infrastructure.persistence.statistics;

final class SellerSettlementReportQueries {

	static final String CUTOFF = """
		/* seller_settlement_report cutoff */
		WITH latest AS (
			SELECT business_date
			FROM settlement_calculation_runs
			WHERE kind = 'DAILY' AND completed
			ORDER BY input_cutoff_at DESC, business_date DESC
			LIMIT 1
		)
		SELECT latest.business_date, EXISTS (
			SELECT 1 FROM settlement_calculation_runs
			WHERE kind = 'RECALCULATE' AND NOT completed
				AND settlement_month BETWEEN :fromMonth
					AND least(:toMonth, to_char(latest.business_date, 'YYYY-MM'))
		) AS rebuilding
		FROM latest
		""";

	private static final String RANGE = """
		WHERE t.seller_id = :sellerId
			AND t.settlement_month BETWEEN :fromMonth AND :toMonth
			AND t.occurred_at >= :fromUtc AND t.occurred_at < :toUtc
		""";

	private static final String CALCULATION_JOINS = """
		LEFT JOIN settlement_target_calculations c ON c.settlement_target_id = t.id
		LEFT JOIN settlement_calculation_runs r ON r.id = c.calculation_run_id AND r.completed
		""";

	private static final String PERIOD_START = """
		date_trunc(:unit, (t.occurred_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Seoul')::date
		""";

	private static final String PAYMENT_COUNT = "count(*) FILTER (WHERE t.target_type = 'PAYMENT') AS payment_count";
	private static final String REFUND_COUNT = "count(*) FILTER (WHERE t.target_type = 'REFUND') AS refund_count";
	private static final String SELLING_CLASS_COUNT =
		"count(DISTINCT t.product_id) FILTER (WHERE t.target_type = 'PAYMENT') AS selling_class_count";

	private static final String COMPLETED_AMOUNTS = """
		count(r.id) AS calculation_completed_count,
		coalesce(sum(c.settlement_base_amount) FILTER
			(WHERE r.id IS NOT NULL AND t.target_type = 'PAYMENT'), 0) AS payment_base,
		coalesce(-sum(c.settlement_base_amount) FILTER
			(WHERE r.id IS NOT NULL AND t.target_type = 'REFUND'), 0) AS refund_base,
		coalesce(sum(c.fee_amount) FILTER (WHERE r.id IS NOT NULL), 0) AS fee_amount,
		coalesce(sum(c.net_amount) FILTER (WHERE r.id IS NOT NULL), 0) AS net_amount
		""";

	private static final String PERIOD_AMOUNTS = """
		SELECT
		""" + PERIOD_START + """
		AS period_start,
		""" + PAYMENT_COUNT + ",\n" + SELLING_CLASS_COUNT + ",\n" + REFUND_COUNT + ",\n" + COMPLETED_AMOUNTS;

	private static final String GROUP_BY_PERIOD = "GROUP BY period_start\n";
	private static final String PERIOD_ORDER = "ORDER BY period_start DESC\n";
	private static final String PERIOD_LIMIT = "LIMIT :size OFFSET :offset\n";

	static final String SELECTED_PAGE_ROWS = """
		/* seller_settlement_report selected_page_rows */
		WITH selected_periods AS (
			SELECT
		""" + PERIOD_START + """
			AS period_start, min(t.occurred_at) AS first_at, max(t.occurred_at) AS last_at
			FROM settlement_targets t
		""" + RANGE + GROUP_BY_PERIOD + PERIOD_ORDER + PERIOD_LIMIT + """
		), selected_bounds AS (
			SELECT min(first_at) AS first_at, max(last_at) AS last_at
			FROM selected_periods
			HAVING count(*) > 0
		), page_targets AS MATERIALIZED (
			SELECT t.id, t.occurred_at, t.target_type, t.product_id
			FROM settlement_targets t
			CROSS JOIN selected_bounds b
		""" + RANGE + """
			AND t.occurred_at BETWEEN b.first_at AND b.last_at
		)
		""" + PERIOD_AMOUNTS + "FROM page_targets t\n" + CALCULATION_JOINS + GROUP_BY_PERIOD + PERIOD_ORDER;

	static final String GROUPED_REPORT = """
		/* seller_settlement_report grouped_report */
		WITH period_totals AS MATERIALIZED (
		""" + PERIOD_AMOUNTS + "FROM settlement_targets t\n" + CALCULATION_JOINS + RANGE + """
			GROUP BY GROUPING SETS ((period_start), ())
		)
		SELECT p.*, (SELECT count(*) FROM period_totals WHERE period_start IS NOT NULL) AS total_periods
		FROM period_totals p WHERE period_start IS NULL
		UNION ALL
		(
			SELECT p.*, 0::bigint AS total_periods
			FROM period_totals p WHERE period_start IS NOT NULL
		""" + PERIOD_ORDER + PERIOD_LIMIT + """
		)
		ORDER BY period_start DESC NULLS FIRST
		""";

	private SellerSettlementReportQueries() {
	}
}
