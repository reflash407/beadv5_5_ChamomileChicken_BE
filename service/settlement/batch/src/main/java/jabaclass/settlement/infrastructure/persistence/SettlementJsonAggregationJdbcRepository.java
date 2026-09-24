package jabaclass.settlement.infrastructure.persistence;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.SettlementAggregationRepository;
import lombok.RequiredArgsConstructor;

@Repository
@Primary
@Profile("!benchmark-job2-sum-groups")
@ConditionalOnProperty(name = "settlement.batch.aggregate.fee-storage", havingValue = "json")
@RequiredArgsConstructor
class SettlementJsonAggregationJdbcRepository implements SettlementAggregationRepository {

	private final SettlementAggregationJdbcRepository tableRepository;
	private final SettlementAggregationBulkUpdater updater;
	private final SettlementJsonFeeStatements documents;

	@Override
	public List<SettlementAggregationTotals> sumCalculations(Set<UUID> settlementIds) {
		return tableRepository.sumCalculations(settlementIds);
	}

	@Override
	public int finalizeSettlements(
		String month, List<? extends SettlementAggregationTotals> totals, SettlementStatus expected, SettlementStatus next
	) {
		if (expected != SettlementStatus.PREPARING) {
			return updater.update(month, totals, expected, next).size();
		}
		return updater.updateWithFeeDocuments(month, totals, expected, next, total -> documents.encode(total.feeLines()));
	}
}
