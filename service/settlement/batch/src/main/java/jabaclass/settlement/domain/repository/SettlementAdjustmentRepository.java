package jabaclass.settlement.domain.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;

public interface SettlementAdjustmentRepository {

	boolean hasUnavailableCandidates(String month, LocalDateTime from, LocalDateTime until, LocalDateTime occurredUntil);

	List<Balance> lockBalances(String month, Set<UUID> sellerIds);

	boolean hasPayoutOrOffset(Set<UUID> ids);

	void appendHistory(UUID runId, List<Change> changes);

	record Balance(UUID sellerId, SettlementAggregationTotals totals, SettlementStatus status, boolean payoutStarted) {
	}

	record Change(SettlementAggregationTotals before, SettlementAggregationTotals after, boolean newSettlement) {
	}
}
