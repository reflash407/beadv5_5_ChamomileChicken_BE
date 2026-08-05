package jabaclass.settlement.infrastructure.batch.reader;

import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;

public class SettlementAggregationIdItemReader extends JdbcCursorItemReader<UUID> {

	public SettlementAggregationIdItemReader(DataSource source, String month, int size) {
		super(source, """
			SELECT s.id
			FROM settlements s
			WHERE s.settlement_month = ? AND s.status = 'PREPARING'
				AND EXISTS (SELECT 1 FROM settlement_target_calculations c WHERE c.settlement_id = s.id)
			ORDER BY s.id
			""", (resultSet, rowNumber) -> resultSet.getObject("id", UUID.class));

		setName("settlementAggregationIdReader");
		setPreparedStatementSetter(statement -> statement.setString(1, month));
		setFetchSize(size);
		setConnectionAutoCommit(false);
		setSaveState(false);
	}
}
