package jabaclass.settlement.infrastructure.batch.reader;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;
import org.springframework.jdbc.core.ArgumentPreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;

import jabaclass.settlement.application.dto.calculation.SettlementCalculationInput;
import jabaclass.settlement.application.dto.calculation.SettlementCalculationRunPlan;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculationStatus;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;

/** 발생 시각순으로 계산 대상을 읽고, 적재 구간으로 늦게 들어온 원천도 포함한다. */
public class SettlementTimeWindowReaders {

	private static final String TARGETS = """
		WITH time_window_targets AS (
			SELECT t.* FROM settlement_targets t
			WHERE t.created_at >= ? AND t.created_at < ? AND t.calculation_status <> 'INVALID'
			UNION ALL
			SELECT t.* FROM settlement_targets t
			WHERE t.created_at < ? AND t.calculation_status = 'ON_HOLD'
		""";
	private static final String DEFERRED = """
			UNION ALL
			SELECT t.* FROM settlement_targets t
			WHERE t.created_at < ? AND t.occurred_at >= ?
			    AND t.calculation_status NOT IN ('ON_HOLD', 'INVALID')
		""";
	private static final String UNCALCULATED = """
		AND NOT EXISTS (
			SELECT 1 FROM settlement_target_calculations c WHERE c.settlement_target_id = t.id
		)
		""";
	private static final String OPEN_MONTH = """
		AND NOT EXISTS (
			SELECT 1 FROM settlements closed WHERE closed.settlement_month = ? AND closed.status <> 'PREPARING'
		)
		""";

	private final DataSource source;
	private final SettlementCalculationWindow window;
	private final Timestamp from;
	private final Timestamp until;
	private final Timestamp deferredFrom;
	private final int size;

	public SettlementTimeWindowReaders(DataSource source, SettlementCalculationWindow window, Instant start, int size) {
		this(source, window, start, null, size);
	}

	public SettlementTimeWindowReaders(DataSource source, SettlementCalculationRunPlan plan, int size) {
		this(source, new SettlementCalculationWindow(plan.month(), plan.businessDate(), plan.inputCutoffAt()),
			plan.inputFromAt(), plan.previousBusinessDate() == null ? null : Timestamp.valueOf(LocalDateTime.ofInstant(
				SettlementCalculationWindow.endOfBusinessDate(plan.previousBusinessDate()), ZoneOffset.UTC)), size);
	}

	private SettlementTimeWindowReaders(
		DataSource source,
		SettlementCalculationWindow window,
		Instant start,
		Timestamp deferredFrom,
		int size
	) {
		if (start.isAfter(window.inputCutoffAt())) {
			throw new IllegalArgumentException("Ingestion start cannot be after the input cutoff.");
		}
		this.source = source;
		this.window = window;
		this.from = Timestamp.valueOf(LocalDateTime.ofInstant(start, ZoneId.systemDefault()));
		this.until = Timestamp.valueOf(window.createdBefore());
		this.deferredFrom = deferredFrom;
		this.size = size;
	}

	public JdbcCursorItemReader<Candidate> calculation(SettlementTargetType type) {
		return cursor("settlement-time-window-" + type, targetsSql() + """
			SELECT t.*
			FROM time_window_targets t
			JOIN settlements s ON s.seller_id = t.seller_id AND s.settlement_month = ?
			WHERE t.target_type = ? AND t.occurred_at < ? AND s.status = 'PREPARING'
			    AND t.settlement_month = ?
			""" + UNCALCULATED + OPEN_MONTH + "ORDER BY t.occurred_at, t.id",
			(row, number) -> mapCandidate(row, type),
			parameters(window.month(), type.name(), Timestamp.valueOf(window.occurredBefore()),
				window.month(), window.month()));
	}

	public JdbcCursorItemReader<UUID> preparation() {
		return cursor("settlement-time-window-preparation", targetsSql() + """
			SELECT eligible.seller_id
			FROM (
				SELECT t.seller_id
				FROM time_window_targets t
				WHERE t.target_type IN ('PAYMENT', 'REFUND') AND t.occurred_at < ?
				    AND t.settlement_month = ?
			""" + UNCALCULATED + """
				UNION
				SELECT c.seller_id
				FROM settlement_target_calculations c
				WHERE c.settlement_id IS NULL AND c.settlement_month <= ? AND c.calculated_at < ?
			) eligible
			WHERE NOT EXISTS (
				SELECT 1 FROM settlements s
				WHERE s.seller_id = eligible.seller_id AND s.settlement_month >= ?
			)
			""" + OPEN_MONTH + "ORDER BY eligible.seller_id",
			(row, number) -> row.getObject("seller_id", UUID.class),
			parameters(Timestamp.valueOf(window.occurredBefore()), window.month(), window.month(),
				Timestamp.valueOf(window.calculatedBefore()), window.month(), window.month()));
	}

	public JdbcCursorItemReader<Candidate> adjustment(SettlementTargetType type) {
		return cursor("settlement-adjustment-" + type, """
			SELECT t.*
			FROM settlement_targets t
			WHERE t.settlement_month = ? AND t.target_type = ?
			    AND t.created_at >= ? AND t.created_at < ? AND t.occurred_at < ?
			    AND t.calculation_status <> 'INVALID'
			""" + UNCALCULATED + "ORDER BY t.created_at, t.id",
			(row, number) -> mapCandidate(row, type),
			window.month(), type.name(), from, until, Timestamp.valueOf(window.occurredBefore()));
	}

	private Candidate mapCandidate(ResultSet row, SettlementTargetType type) throws SQLException {
		return new Candidate(
			SettlementTargetCalculationItemReader.mapTarget(row, type),
			SettlementTargetCalculationStatus.ON_HOLD.name().equals(row.getString("calculation_status"))
		);
	}

	private String targetsSql() {
		return TARGETS + (deferredFrom == null ? "" : DEFERRED) + ")\n";
	}

	private Object[] parameters(Object... filters) {
		List<Object> parameters = new ArrayList<>(List.of(from, until, from));
		if (deferredFrom != null) {
			parameters.add(from);
			parameters.add(deferredFrom);
		}
		Collections.addAll(parameters, filters);
		return parameters.toArray();
	}

	private <T> JdbcCursorItemReader<T> cursor(String name, String sql, RowMapper<T> mapper, Object... parameters) {
		JdbcCursorItemReader<T> reader = new JdbcCursorItemReader<>(source, sql, mapper);
		reader.setName(name);
		reader.setPreparedStatementSetter(new ArgumentPreparedStatementSetter(parameters));
		reader.setFetchSize(size);
		reader.setConnectionAutoCommit(false);
		reader.setSaveState(false);
		return reader;
	}

	public record Candidate(SettlementCalculationInput input, boolean onHold) {
	}
}
