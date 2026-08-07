package jabaclass.settlement.infrastructure.persistence;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementFeeLine;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.SettlementAggregationRepository;
import jabaclass.settlement.domain.repository.SettlementFeeStatementRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class SettlementAggregationJdbcRepository implements SettlementAggregationRepository {

	private final NamedParameterJdbcTemplate jdbc;
	private final SettlementFeeStatementRepository statements;
	private final SettlementAggregationBulkUpdater updater;

	@Override
	public List<SettlementAggregationTotals> sumCalculations(Set<UUID> settlementIds) {
		if (settlementIds.isEmpty()) {
			return List.of();
		}

		return jdbc.query("""
			SELECT c.settlement_id, SUM(c.settlement_base_amount) AS gross,
			       SUM(c.fee_amount) AS fee, SUM(c.net_amount) AS net, COUNT(*) AS total_count,
			       c.applied_fee_rate
			FROM settlement_target_calculations c
			WHERE c.settlement_id IN (:ids)
			GROUP BY c.settlement_id, c.applied_fee_rate
			""", Map.of("ids", settlementIds), rows -> {
				Map<UUID, MonthlySum> sums = new LinkedHashMap<>();
				while (rows.next()) {
					UUID id = rows.getObject("settlement_id", UUID.class);
					SettlementFeeLine line = new SettlementFeeLine(
						SettlementFeeLine.rateMicros(rows.getBigDecimal("applied_fee_rate")),
						rows.getBigDecimal("gross"), rows.getBigDecimal("fee"), rows.getLong("total_count")
					);
					sums.computeIfAbsent(id, MonthlySum::new).add(line, rows.getBigDecimal("net"));
				}
				return sums.values().stream().map(MonthlySum::total).toList();
			});
	}

	private static final class MonthlySum {
		private final UUID id;
		private final List<SettlementFeeLine> lines = new ArrayList<>();
		private BigDecimal gross = BigDecimal.ZERO;
		private BigDecimal fee = BigDecimal.ZERO;
		private BigDecimal net = BigDecimal.ZERO;
		private long count;

		MonthlySum(UUID id) {
			this.id = id;
		}

		void add(SettlementFeeLine line, BigDecimal netAmount) {
			lines.add(line);
			gross = gross.add(line.base());
			fee = fee.add(line.fee());
			net = net.add(netAmount);
			count += line.count();
		}

		SettlementAggregationTotals total() {
			return new SettlementAggregationTotals(id, gross, fee, net, count, lines);
		}
	}

	@Override
	public int finalizeSettlements(String month, List<? extends SettlementAggregationTotals> totals,
		SettlementStatus expected, SettlementStatus next
	) {
		List<SettlementAggregationTotals> finalized = updater.update(month, totals, expected, next);
		statements.insert(finalized);
		return finalized.size();
	}
}
