package jabaclass.settlement.infrastructure.batch.reader;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.LegacySettlementCalculationLink;

/** 전환 전에 먼저 저장된 미연결 계산 결과를 반영월에 연결한다. */
public class LegacySettlementCalculationItemReader extends JdbcCursorItemReader<LegacySettlementCalculationLink> {

	public LegacySettlementCalculationItemReader(DataSource source, SettlementCalculationWindow window, int size) {
		super(source, """
			SELECT c.id, s.id AS settlement_id, c.settlement_base_amount, c.fee_amount, c.net_amount
			FROM settlement_target_calculations c
			JOIN settlements s ON s.seller_id = c.seller_id AND s.settlement_month = ?
			WHERE c.settlement_id IS NULL AND c.settlement_month <= ? AND c.calculated_at < ?
				AND s.status = 'PREPARING'
				AND NOT EXISTS (
					SELECT 1 FROM settlements closed
					WHERE closed.settlement_month = ? AND closed.status <> 'PREPARING'
				)
			ORDER BY c.id
			""", (resultSet, rowNumber) -> {
			UUID calculationId = resultSet.getObject("id", UUID.class);
			BigDecimal gross = resultSet.getBigDecimal("settlement_base_amount");
			BigDecimal fee = resultSet.getBigDecimal("fee_amount");
			BigDecimal net = resultSet.getBigDecimal("net_amount");
			if (fee == null || net == null || gross.subtract(fee).compareTo(net) != 0) {
				throw new BusinessException(SettlementErrorCode.SETTLEMENT_AGGREGATION_MISMATCH,
					"calculationId=" + calculationId);
			}
			return new LegacySettlementCalculationLink(calculationId, resultSet.getObject("settlement_id", UUID.class));
		});

		setName("legacySettlementCalculationReader");
		setPreparedStatementSetter(statement -> {
			statement.setString(1, window.month());
			statement.setString(2, window.month());
			statement.setTimestamp(3, Timestamp.valueOf(window.calculatedBefore()));
			statement.setString(4, window.month());
		});
		setFetchSize(size);
		setConnectionAutoCommit(false);
		setSaveState(false);
	}
}
