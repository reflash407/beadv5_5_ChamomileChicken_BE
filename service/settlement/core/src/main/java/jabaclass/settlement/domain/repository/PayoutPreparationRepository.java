package jabaclass.settlement.domain.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jabaclass.settlement.domain.model.payout.PayoutBatch;
import jabaclass.settlement.domain.model.payout.PayoutItem;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;

public interface PayoutPreparationRepository {

	UUID nextPreparedBatchId(String month, UUID afterId, Instant now);

	List<Candidate> lockCandidates(String month, List<UUID> settlementIds);

	Map<UUID, LatestAttempt> latestAttempts(List<UUID> settlementIds);

	void savePrepared(PayoutBatch batch, List<PayoutItem> items);

	int consumeRetryApprovals(List<UUID> itemIds);

	int updateSettlements(List<SettlementAssignment> assignments, SettlementStatus expected,
		SettlementStatus next, LocalDateTime now);

	record Candidate(UUID settlementId, BigDecimal payoutAmount, String destination) {
	}

	record LatestAttempt(UUID itemId, int attemptNo, BigDecimal amount, boolean retryApproved,
		PayoutItem.Status itemStatus, PayoutBatch.Status batchStatus) {
	}

	record SettlementAssignment(UUID settlementId, UUID payoutItemId) {
	}
}
