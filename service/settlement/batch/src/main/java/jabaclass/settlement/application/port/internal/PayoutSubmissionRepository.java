package jabaclass.settlement.application.port.internal;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jabaclass.settlement.domain.model.payout.PayoutBatch;
import jabaclass.settlement.domain.model.payout.PayoutItem;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;

public interface PayoutSubmissionRepository {

	SubmissionBatch lockBatch(UUID batchId, UUID token, PayoutBatch.Status status);

	List<SubmissionItem> findItems(UUID batchId);

	List<LinkedSettlement> lockLinkedSettlements(List<UUID> itemIds);

	void saveReceipts(List<ReceiptUpdate> receipts);

	void deferChecks(Map<Instant, List<UUID>> itemIdsByCheckAt);

	void closeItems(List<UUID> itemIds, PayoutItem.Status status, String code, Instant finalizedAt);

	void updateSettlements(List<SettlementUpdate> updates, Instant now);

	void resolve(UUID batchId, PayoutBatch.Status status, String code, Instant checkAt);

	Map<String, UUID> findProviderIdOwners(List<String> providerIds);

	void recordFinding(String id, String kind, String reference, String providerId, LocalDate date, Instant now);

	record SubmissionBatch(UUID id, LocalDate expectedPayoutDate) {
	}

	record SubmissionItem(
		UUID id, UUID settlementId, String reference, String providerId, String destination, BigDecimal amount,
		String currency, PayoutItem.Status status
	) {
	}

	record LinkedSettlement(UUID id, UUID operationId, SettlementStatus status, LocalDateTime transferredAt) {
	}

	record ReceiptUpdate(
		UUID itemId, PayoutItem.Status previousStatus, PayoutItem.Status status, String providerId,
		String providerStatus, LocalDate payoutDate, String errorCode, Instant checkAt
	) {
	}

	record SettlementUpdate(UUID id, SettlementStatus status, UUID operationId, LocalDateTime transferredAt) {
	}
	final class ProviderIdConflict extends RuntimeException {
		public ProviderIdConflict(Throwable cause) {
			super(cause);
		}
	}
}
