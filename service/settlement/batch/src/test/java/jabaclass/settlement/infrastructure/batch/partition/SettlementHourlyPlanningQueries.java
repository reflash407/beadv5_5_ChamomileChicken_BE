package jabaclass.settlement.infrastructure.batch.partition;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationRange.Boundary;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationCandidates;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationWindow;

class SettlementHourlyPlanningQueries {

	private static final String COUNT_BY_HOUR = """
		SELECT date_trunc('hour', t.occurred_at) AS hour_start, COUNT(*) AS candidate_count
		%s
		GROUP BY 1
		ORDER BY 1
		""".formatted(SettlementCalculationCandidates.FROM);
	private static final String RANKED_HOUR = """
		SELECT occurred_at, id
		FROM (
			SELECT t.occurred_at, t.id, ROW_NUMBER() OVER (%s) AS position
			%s
			AND t.occurred_at >= ? AND t.occurred_at < ?
		) ranked
		WHERE position <= ? AND position IN (%s)
		ORDER BY position
		""";

	private final JdbcTemplate jdbc;

	SettlementHourlyPlanningQueries(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	List<HourCount> countByHour(SettlementCalculationWindow window, SettlementTargetType type) {
		return jdbc.query(COUNT_BY_HOUR, (row, number) -> new HourCount(
			row.getTimestamp("hour_start").toLocalDateTime(), row.getLong("candidate_count")
		), SettlementCalculationCandidates.parameters(window, type));
	}

	List<Boundary> findBoundariesWithinHour(
		SettlementCalculationWindow window,
		SettlementTargetType type,
		LocalDateTime hourStart,
		List<Long> positions
	) {
		String placeholders = String.join(", ", Collections.nCopies(positions.size(), "?"));
		String sql = RANKED_HOUR.formatted(
			SettlementCalculationCandidates.ORDER_BY, SettlementCalculationCandidates.FROM, placeholders);

		Object[] candidates = SettlementCalculationCandidates.parameters(window, type);
		int offset = candidates.length;
		Object[] parameters = Arrays.copyOf(candidates, offset + 3 + positions.size());
		parameters[offset] = Timestamp.valueOf(hourStart);
		parameters[offset + 1] = Timestamp.valueOf(hourStart.plusHours(1));
		parameters[offset + 2] = positions.getLast();
		for (int index = 0; index < positions.size(); index++) {
			parameters[offset + 3 + index] = positions.get(index);
		}

		return jdbc.query(sql, (row, number) -> new Boundary(
			row.getTimestamp("occurred_at").toLocalDateTime(), row.getObject("id", UUID.class)
		), parameters);
	}

	record HourCount(LocalDateTime start, long count) {
	}
}
