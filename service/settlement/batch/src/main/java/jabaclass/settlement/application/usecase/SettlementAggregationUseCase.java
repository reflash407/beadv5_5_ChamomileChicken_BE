package jabaclass.settlement.application.usecase;

import java.util.List;
import java.util.UUID;

import jabaclass.settlement.application.dto.SettlementAggregationResult;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;

public interface SettlementAggregationUseCase {

	SettlementAggregationResult aggregate(String month, List<UUID> settlementIds);

	int finalizeSettlements(String month, List<? extends SettlementAggregationTotals> totals);
}
