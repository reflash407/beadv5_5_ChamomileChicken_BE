package jabaclass.settlement.infrastructure.batch.reader;

import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;

public class PayoutCandidateItemReader extends JdbcCursorItemReader<UUID> {

	private static final String CANDIDATES = """
		SELECT s.id
		FROM settlements s
		JOIN settlement_payout_destinations d ON d.seller_id = s.seller_id AND d.enabled
		LEFT JOIN settlement_offset_results o ON o.settlement_id = s.id
		WHERE s.settlement_month = ? AND s.status = 'CREATED'
			AND NOT EXISTS (
				SELECT 1 FROM settlements debt WHERE debt.seller_id = s.seller_id
				AND debt.settlement_month < s.settlement_month AND debt.settlement_amount < 0
				AND debt.status = 'CREATED'
			)
			AND COALESCE(o.payout_amount, s.settlement_amount) > 0
		ORDER BY s.seller_id
		""";

	public PayoutCandidateItemReader(DataSource dataSource, String month) {
		super(dataSource, CANDIDATES, (row, number) -> row.getObject("id", UUID.class));
		setName("toss-payout-candidates");
		setPreparedStatementSetter(statement -> statement.setString(1, month));
		setFetchSize(100);
		setConnectionAutoCommit(false);
		setSaveState(false);
	}
}
