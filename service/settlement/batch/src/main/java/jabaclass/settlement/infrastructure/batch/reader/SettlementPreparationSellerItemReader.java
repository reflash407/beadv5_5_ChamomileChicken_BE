package jabaclass.settlement.infrastructure.batch.reader;

import java.sql.Timestamp;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;

public class SettlementPreparationSellerItemReader extends JdbcCursorItemReader<UUID> {

	public SettlementPreparationSellerItemReader(DataSource source, SettlementCalculationWindow window, int size) {
		super(source, """
			SELECT eligible.seller_id
			FROM (
				SELECT t.seller_id
				FROM settlement_targets t
				WHERE t.target_type IN ('PAYMENT', 'REFUND')
					AND t.calculation_status IN ('PENDING', 'ON_HOLD')
					AND t.occurred_at < ? AND t.created_at < ?
				UNION
				SELECT c.seller_id
				FROM settlement_target_calculations c
				WHERE c.settlement_id IS NULL AND c.settlement_month <= ? AND c.calculated_at < ?
			) eligible
			WHERE NOT EXISTS (
				SELECT 1 FROM settlements s
				WHERE s.seller_id = eligible.seller_id AND s.settlement_month >= ?
			)
			AND NOT EXISTS (
				SELECT 1 FROM settlements closed WHERE closed.settlement_month = ? AND closed.status <> 'PREPARING'
			)
			ORDER BY eligible.seller_id
			""", (resultSet, rowNumber) -> resultSet.getObject("seller_id", UUID.class));

		setName("settlementPreparationSellerReader");
		setPreparedStatementSetter(statement -> {
			statement.setTimestamp(1, Timestamp.valueOf(window.occurredBefore()));
			statement.setTimestamp(2, Timestamp.valueOf(window.createdBefore()));
			statement.setString(3, window.month());
			statement.setTimestamp(4, Timestamp.valueOf(window.calculatedBefore()));
			statement.setString(5, window.month());
			statement.setString(6, window.month());
		});
		setFetchSize(size);
		setConnectionAutoCommit(false);
		setSaveState(false);
	}
}
