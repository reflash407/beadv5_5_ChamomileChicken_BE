package jabaclass.settlement.infrastructure.batch.reader;

import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;

public class SettlementOffsetCandidateItemReader extends JdbcCursorItemReader<UUID> {

	private static final String CANDIDATES = """
		WITH sellers_with_open_debt AS (
			SELECT DISTINCT debt.seller_id
			FROM settlements debt
			WHERE debt.settlement_month < ? AND debt.status = 'CREATED' AND debt.settlement_amount < 0
				AND -debt.settlement_amount > COALESCE((
					SELECT SUM(o.amount) FROM settlement_offsets o WHERE o.debt_settlement_id = debt.id
				), 0)
		)
		SELECT credit.id
		FROM sellers_with_open_debt debt
		JOIN settlements credit ON credit.seller_id = debt.seller_id
		WHERE credit.settlement_month = ? AND credit.status = 'CREATED' AND credit.settlement_amount > 0
		ORDER BY credit.seller_id
		""";

	public SettlementOffsetCandidateItemReader(DataSource dataSource, String month, int fetchSize) {
		super(dataSource, CANDIDATES, (row, number) -> row.getObject("id", UUID.class));
		setName("settlement-offset-candidates");
		setPreparedStatementSetter(statement -> {
			statement.setString(1, month);
			statement.setString(2, month);
		});
		setFetchSize(fetchSize);
		setConnectionAutoCommit(false);
		// Committed offsets change the result set. Reopen from its start on restart.
		setSaveState(false);
	}
}
