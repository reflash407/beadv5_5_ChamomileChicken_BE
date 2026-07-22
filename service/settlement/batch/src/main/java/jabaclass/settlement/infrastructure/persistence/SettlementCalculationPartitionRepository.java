package jabaclass.settlement.infrastructure.persistence;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationRange.Boundary;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationCandidates;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationWindow;

@Repository
public class SettlementCalculationPartitionRepository {

	private static final String COUNT = "SELECT COUNT(*)\n" + SettlementCalculationCandidates.FROM;
	private static final String RANKED_CANDIDATES = """
		SELECT occurred_at, id
		FROM (
			SELECT t.occurred_at, t.id, ROW_NUMBER() OVER (%s) AS position
			%s
		) ranked
		WHERE position <= ? AND position IN (%s)
		ORDER BY position
		""";

	private final JdbcTemplate jdbc;

	public SettlementCalculationPartitionRepository(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public long count(SettlementCalculationWindow window, SettlementTargetType type) {
		return jdbc.queryForObject(COUNT, Long.class, SettlementCalculationCandidates.parameters(window, type));
	}

	public List<Boundary> findBoundaries(
		SettlementCalculationWindow window,
		SettlementTargetType type,
		List<Long> positions
	) {
		Object[] candidates = SettlementCalculationCandidates.parameters(window, type);
		String placeholders = String.join(", ", Collections.nCopies(positions.size(), "?"));
		String sql = RANKED_CANDIDATES.formatted(
			SettlementCalculationCandidates.ORDER_BY, SettlementCalculationCandidates.FROM, placeholders);
		Object[] parameters = Arrays.copyOf(candidates, candidates.length + 1 + positions.size());
		parameters[candidates.length] = positions.getLast();
		for (int index = 0; index < positions.size(); index++) {
			parameters[candidates.length + 1 + index] = positions.get(index);
		}
		return jdbc.query(sql, (row, number) -> new Boundary(
			row.getTimestamp("occurred_at").toLocalDateTime(), row.getObject("id", UUID.class)
		), parameters);
	}
}
