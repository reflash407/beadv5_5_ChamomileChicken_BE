package jabaclass.settlement.infrastructure.batch.reader;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;
import org.springframework.jdbc.core.ArgumentPreparedStatementSetter;

import jabaclass.settlement.application.dto.calculation.SettlementCalculationInput;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationRange;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationRange.Boundary;

/** 미계산 원천을 커서로 읽는다. 재시작은 행 번호 대신 원천의 계산 상태를 기준으로 한다. */
public class SettlementTargetCalculationItemReader extends JdbcCursorItemReader<SettlementCalculationInput> {

	public SettlementTargetCalculationItemReader(
		DataSource dataSource,
		SettlementCalculationWindow window,
		SettlementTargetType targetType,
		int chunkSize
	) {
		this(dataSource, window, targetType, chunkSize, SettlementCalculationRange.UNBOUNDED);
	}

	public SettlementTargetCalculationItemReader(
		DataSource dataSource,
		SettlementCalculationWindow window,
		SettlementTargetType targetType,
		int chunkSize,
		SettlementCalculationRange range
	) {
		super(
			dataSource,
			selectSql(range),
			(resultSet, rowNumber) -> mapTarget(resultSet, targetType)
		);

		setName("settlement-" + targetType);
		setPreparedStatementSetter(new ArgumentPreparedStatementSetter(parameters(window, targetType, range)));
		setFetchSize(chunkSize);
		setConnectionAutoCommit(false);
		setSaveState(false);
	}

	static SettlementCalculationInput mapTarget(ResultSet resultSet, SettlementTargetType targetType)
		throws SQLException {
		return new SettlementCalculationInput(
			resultSet.getObject("id", UUID.class),
			resultSet.getObject("seller_id", UUID.class),
			resultSet.getObject("order_id", UUID.class),
			resultSet.getObject("payment_id", UUID.class),
			resultSet.getObject("refund_id", UUID.class),
			resultSet.getObject("order_cancellation_id", UUID.class),
			resultSet.getObject("product_id", UUID.class),
			targetType,
			resultSet.getString("settlement_month"),
			resultSet.getBigDecimal("settlement_base_amount"),
			resultSet.getTimestamp("occurred_at").toLocalDateTime(),
			resultSet.getInt("quantity")
		);
	}

	private static String selectSql(SettlementCalculationRange range) {
		StringBuilder sql = new StringBuilder("SELECT t.*\n").append(SettlementCalculationCandidates.FROM);
		if (range.startInclusive() != null) {
			sql.append("AND (t.occurred_at, t.id) >= (?, ?)\n");
		}
		if (range.endExclusive() != null) {
			sql.append("AND (t.occurred_at, t.id) < (?, ?)\n");
		}
		return sql.append(SettlementCalculationCandidates.ORDER_BY).toString();
	}

	private static Object[] parameters(
		SettlementCalculationWindow window,
		SettlementTargetType targetType,
		SettlementCalculationRange range
	) {
		List<Object> parameters = new ArrayList<>(Arrays.asList(SettlementCalculationCandidates.parameters(window, targetType)));
		appendBoundary(parameters, range.startInclusive());
		appendBoundary(parameters, range.endExclusive());
		return parameters.toArray();
	}

	private static void appendBoundary(List<Object> parameters, Boundary boundary) {
		if (boundary != null) {
			parameters.add(Timestamp.valueOf(boundary.occurredAt()));
			parameters.add(boundary.id());
		}
	}
}
