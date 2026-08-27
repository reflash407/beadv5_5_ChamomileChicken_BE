package jabaclass.settlement.infrastructure.batch.reader;

import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;

import jabaclass.settlement.domain.model.SettlementCalculationForAggregation;

public class SettlementRedisCalculationItemReader extends JdbcCursorItemReader<SettlementCalculationForAggregation> {

	public SettlementRedisCalculationItemReader(DataSource source, String month, int size) {
		super(source, """
			SELECT c.settlement_id, c.settlement_base_amount, c.fee_amount, c.net_amount, c.applied_fee_rate
			FROM settlement_target_calculations c
			JOIN settlements s ON s.id = c.settlement_id
			WHERE s.settlement_month = ? AND s.status = 'PREPARING'
			""", (resultSet, rowNumber) -> new SettlementCalculationForAggregation(
			resultSet.getObject("settlement_id", UUID.class),
			resultSet.getBigDecimal("settlement_base_amount"),
			resultSet.getBigDecimal("fee_amount"),
			resultSet.getBigDecimal("net_amount"),
			resultSet.getBigDecimal("applied_fee_rate")
		));

		setName("settlementRedisCalculationReader");
		setPreparedStatementSetter(statement -> statement.setString(1, month));
		setFetchSize(size);
		setConnectionAutoCommit(false);
		setSaveState(false);
	}
}
