package jabaclass.settlement.infrastructure.persistence;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementFeeLine;
import jabaclass.settlement.domain.repository.SettlementFeeStatementRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class SettlementFeeStatementJdbcRepository implements SettlementFeeStatementRepository {

	private static final int MAX_INSERT_ROWS = 1_000;

	private final NamedParameterJdbcTemplate jdbc;
	private final SettlementJsonFeeStatements documents;

	@Override
	public void insert(List<? extends SettlementAggregationTotals> totals) {
		List<Object[]> rows = totals.stream()
			.flatMap(total -> total.feeLines().stream().map(line -> values(total.settlementId(), line)))
			.toList();

		for (int offset = 0; offset < rows.size(); offset += MAX_INSERT_ROWS) {
			List<Object[]> group = rows.subList(offset, Math.min(offset + MAX_INSERT_ROWS, rows.size()));
			int inserted = jdbc.update("""
				INSERT INTO settlement_fee_statements
					(settlement_id, rate_micros, base_amount, fee_amount, transaction_count)
				VALUES :rows
				""", new MapSqlParameterSource("rows", group));

			if (inserted != group.size()) {
				throw new DataIntegrityViolationException(
					"정산 수수료 명세 INSERT 영향 행 수 불일치. expected=" + group.size() + ", inserted=" + inserted
				);
			}
		}
	}

	@Override
	public void addFromCalculations(List<UUID> calculationIds) {
		if (calculationIds.isEmpty()) {
			return;
		}

		jdbc.update("""
			MERGE INTO settlement_fee_statements AS current_line
			USING (
				SELECT c.settlement_id, coalesce(cast(c.applied_fee_rate * 1000000 as bigint), -1) AS rate_micros,
					sum(c.settlement_base_amount) AS base_amount, sum(c.fee_amount) AS fee_amount,
					count(*) AS transaction_count
				FROM settlement_target_calculations c JOIN settlements s ON s.id = c.settlement_id
				WHERE c.id IN (:calculationIds) AND s.fee_statement_lines IS NULL
				GROUP BY c.settlement_id, c.applied_fee_rate
			) AS added
			ON current_line.settlement_id = added.settlement_id AND current_line.rate_micros = added.rate_micros
			WHEN MATCHED THEN UPDATE SET
				base_amount = current_line.base_amount + added.base_amount,
				fee_amount = current_line.fee_amount + added.fee_amount,
				transaction_count = current_line.transaction_count + added.transaction_count
			WHEN NOT MATCHED THEN INSERT
				(settlement_id, rate_micros, base_amount, fee_amount, transaction_count)
				VALUES (added.settlement_id, added.rate_micros, added.base_amount, added.fee_amount, added.transaction_count)
			""", Map.of("calculationIds", calculationIds));
		documents.addFromCalculations(calculationIds);
	}

	private static Object[] values(UUID settlementId, SettlementFeeLine line) {
		return new Object[] {settlementId, line.rateMicros(), line.base(), line.fee(), line.count()};
	}
}
