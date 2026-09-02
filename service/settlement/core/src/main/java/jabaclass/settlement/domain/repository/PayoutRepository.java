package jabaclass.settlement.domain.repository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import jabaclass.settlement.domain.model.payout.PayoutWebhookInbox;
import jabaclass.settlement.domain.model.payout.PayoutBatch;
import jabaclass.settlement.domain.model.payout.PayoutItem;

public interface PayoutRepository {

	PayoutBatch lockBatch(UUID id);

	List<PayoutBatch> lockPreviousBatches(UUID batchId);

	List<UUID> recoverableBatchIds(Instant now, int limit);

	List<PayoutItem> items(UUID batchId);

	boolean isBatchUnderReview(UUID id);

	Page<PayoutItem> attempts(
		UUID settlementId, Pageable page
	);

	PayoutItem latest(UUID settlementId);

	PayoutItem getItem(UUID id);

	PayoutItem refreshItem(UUID id);

	UUID findBatchByReference(String reference, String providerId);

	List<UUID> dueItemIds(String scope, Instant now, int limit);

	List<PayoutItem> auditItems(LocalDate from, LocalDate to, String scope);

	void insertWebhook(PayoutWebhookInbox webhook);

	boolean webhookExists(String eventId);

	PayoutWebhookInbox lockWebhook(String eventId);

	List<String> dueWebhookIds(Instant now, int limit);

	void recordFinding(
		String kind, String reference, String providerId, LocalDate from, LocalDate to, Instant now
	);
}
