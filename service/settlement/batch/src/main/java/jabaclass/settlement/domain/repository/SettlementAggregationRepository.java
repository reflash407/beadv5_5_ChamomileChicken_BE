package jabaclass.settlement.domain.repository;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;

public interface SettlementAggregationRepository {

	List<SettlementAggregationTotals> sumCalculations(Set<UUID> settlementIds);

	int finalizeSettlements(String month, List<? extends SettlementAggregationTotals> totals,
		SettlementStatus expected, SettlementStatus next
	);
}
