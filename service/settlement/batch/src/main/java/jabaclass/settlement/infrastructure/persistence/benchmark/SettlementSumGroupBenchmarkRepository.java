package jabaclass.settlement.infrastructure.persistence.benchmark;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.SettlementAggregationRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementAggregationJdbcRepository;

/** Lets the benchmark vary SUM query width while keeping the settlement write chunk fixed. */
@Component
@Primary
@Profile("benchmark-job2-sum-groups")
public class SettlementSumGroupBenchmarkRepository implements SettlementAggregationRepository {

	private final SettlementAggregationJdbcRepository repository;
	private final int groupSize;

	public SettlementSumGroupBenchmarkRepository(
		SettlementAggregationJdbcRepository repository,
		@Value("${settlement.benchmark.aggregate.sum-group-size}") int groupSize
	) {
		if (groupSize < 1) {
			throw new IllegalArgumentException("SUM group size must be positive");
		}
		this.repository = repository;
		this.groupSize = groupSize;
	}

	@Override
	public List<SettlementAggregationTotals> sumCalculations(Set<UUID> settlementIds) {
		List<UUID> orderedIds = settlementIds.stream().sorted().toList();
		List<SettlementAggregationTotals> totals = new ArrayList<>(orderedIds.size());

		for (int start = 0; start < orderedIds.size(); start += groupSize) {
			int end = Math.min(start + groupSize, orderedIds.size());
			totals.addAll(repository.sumCalculations(new LinkedHashSet<>(orderedIds.subList(start, end))));
		}
		totals.sort(Comparator.comparing(SettlementAggregationTotals::settlementId));
		return totals;
	}

	@Override
	public int finalizeSettlements(
		String month,
		List<? extends SettlementAggregationTotals> totals,
		SettlementStatus expected,
		SettlementStatus next
	) {
		return repository.finalizeSettlements(month, totals, expected, next);
	}
}
