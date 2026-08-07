package jabaclass.settlement.domain.repository;

import java.util.List;
import java.util.UUID;

import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;

public interface SettlementFeeStatementRepository {

	void insert(List<? extends SettlementAggregationTotals> totals);

	void addFromCalculations(List<UUID> calculationIds);
}
