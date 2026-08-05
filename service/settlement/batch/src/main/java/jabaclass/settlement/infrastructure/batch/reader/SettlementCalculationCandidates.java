package jabaclass.settlement.infrastructure.batch.reader;

import java.sql.Timestamp;

import jabaclass.settlement.domain.model.settlement.SettlementTargetType;

/** Reader와 파티션 계획이 동일한 계산 대상을 선택하도록 조회 조건을 공유한다. */
public final class SettlementCalculationCandidates {

	public static final String FROM = """
		FROM settlement_targets t
		JOIN settlements s ON s.seller_id = t.seller_id AND s.settlement_month = ?
		WHERE t.target_type = ?
			AND t.calculation_status IN ('PENDING', 'ON_HOLD')
			AND t.occurred_at < ?
			AND t.created_at < ?
			AND s.status = 'PREPARING'
			AND NOT EXISTS (
				SELECT 1 FROM settlements closed
				WHERE closed.settlement_month = ? AND closed.status <> 'PREPARING'
			)
		""";
	public static final String ORDER_BY = "ORDER BY t.occurred_at, t.id";

	private SettlementCalculationCandidates() {
	}

	public static Object[] parameters(SettlementCalculationWindow window, SettlementTargetType type) {
		return new Object[] {
			window.month(),
			type.name(),
			Timestamp.valueOf(window.occurredBefore()),
			Timestamp.valueOf(window.createdBefore()),
			window.month()
		};
	}
}
