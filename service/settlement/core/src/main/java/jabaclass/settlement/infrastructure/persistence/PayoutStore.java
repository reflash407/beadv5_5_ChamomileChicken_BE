package jabaclass.settlement.infrastructure.persistence;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.payout.PayoutFinding;
import jabaclass.settlement.domain.model.payout.PayoutWebhookInbox;
import jabaclass.settlement.domain.model.payout.PayoutBatch;
import jabaclass.settlement.domain.model.payout.PayoutItem;
import jabaclass.settlement.domain.model.payout.PayoutItem.Status;
import jabaclass.settlement.domain.repository.PayoutRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class PayoutStore implements PayoutRepository {

	private final EntityManager entities;

	@Override
	public PayoutBatch lockBatch(UUID id) {
		return entities.find(PayoutBatch.class, id, LockModeType.PESSIMISTIC_WRITE);
	}

	@Override
	public List<PayoutBatch> lockPreviousBatches(UUID batchId) {
		return entities.createQuery("""
			SELECT b FROM PayoutBatch b WHERE b.id IN (
				SELECT previous.batchId FROM PayoutItem current
				JOIN PayoutItem previous ON previous.id = current.retryOfItemId
				WHERE current.batchId = :batchId
			)
			ORDER BY b.id
			""", PayoutBatch.class).setParameter("batchId", batchId)
			.setLockMode(LockModeType.PESSIMISTIC_READ).getResultList();
	}

	@Override
	public List<UUID> recoverableBatchIds(Instant now, int limit) {
		return entities.createQuery("""
			SELECT b.id FROM PayoutBatch b
			WHERE (b.status = :sending AND b.leaseUntil <= :now)
				OR (b.status = :unknown AND b.nextRetryAt <= :now AND (b.leaseUntil IS NULL OR b.leaseUntil <= :now))
			ORDER BY b.nextRetryAt, b.id
			""", UUID.class).setParameter("now", now)
			.setParameter("sending", PayoutBatch.Status.SENDING)
			.setParameter("unknown", PayoutBatch.Status.UNKNOWN)
			.setMaxResults(limit).getResultList();
	}

	@Override
	public List<PayoutItem> items(UUID batchId) {
		return entities.createQuery("SELECT i FROM PayoutItem i WHERE i.batchId = :id ORDER BY i.id",
			PayoutItem.class).setParameter("id", batchId).getResultList();
	}

	@Override
	public boolean isBatchUnderReview(UUID id) {
		PayoutBatch batch = entities.find(PayoutBatch.class, id);
		return batch != null && batch.getStatus() == PayoutBatch.Status.NEEDS_REVIEW;
	}

	@Override
	public Page<PayoutItem> attempts(
		UUID settlementId, Pageable page
	) {
		List<PayoutItem> items = entities.createQuery("""
			SELECT i FROM PayoutItem i WHERE i.settlementId = :id ORDER BY i.attemptNo DESC
			""", PayoutItem.class).setParameter("id", settlementId)
			.setFirstResult(Math.toIntExact(page.getOffset())).setMaxResults(page.getPageSize()).getResultList();
		long count = entities.createQuery("SELECT COUNT(i) FROM PayoutItem i WHERE i.settlementId = :id", Long.class)
			.setParameter("id", settlementId).getSingleResult();
		return new PageImpl<>(items, page, count);
	}

	@Override
	public PayoutItem latest(UUID settlementId) {
		return entities.createQuery("""
			SELECT i FROM PayoutItem i WHERE i.settlementId = :id ORDER BY i.attemptNo DESC
			""", PayoutItem.class).setParameter("id", settlementId).setMaxResults(1).getSingleResultOrNull();
	}

	@Override
	public PayoutItem getItem(UUID id) {
		return entities.find(PayoutItem.class, id);
	}

	@Override
	public PayoutItem refreshItem(UUID id) {
		PayoutItem item = entities.find(PayoutItem.class, id);
		entities.refresh(item);
		return item;
	}

	@Override
	public UUID findBatchByReference(String reference, String providerId) {
		return entities.createQuery("""
			SELECT i.batchId FROM PayoutItem i
			WHERE (:ref IS NOT NULL AND i.refPayoutId = :ref) OR (:ref IS NULL AND i.providerPayoutId = :provider)
			""", UUID.class).setParameter("ref", reference).setParameter("provider", providerId)
			.getSingleResultOrNull();
	}

	@Override
	public List<UUID> dueItemIds(String scope, Instant now, int limit) {
		return entities.createQuery("""
			SELECT i.id FROM PayoutItem i JOIN PayoutBatch b ON b.id = i.batchId
			WHERE i.nextCheckAt <= :now AND i.status IN :states
				AND b.providerScope = :scope AND b.status <> :review
			ORDER BY i.nextCheckAt, i.id
			""", UUID.class).setParameter("now", now).setParameter("states", List.of(Status.ACCEPTED, Status.PROCESSING))
			.setParameter("scope", scope).setParameter("review", PayoutBatch.Status.NEEDS_REVIEW)
			.setMaxResults(limit).getResultList();
	}

	@Override
	public List<PayoutItem> auditItems(LocalDate from, LocalDate to, String scope) {
		return entities.createQuery("""
			SELECT i FROM PayoutItem i JOIN PayoutBatch b ON b.id = i.batchId
			WHERE b.providerScope = :scope AND b.attemptCount > 0 AND (i.expectedPayoutDate BETWEEN :from AND :to OR i.providerPayoutDate BETWEEN :from AND :to)
				AND i.status <> :rejected
			""", PayoutItem.class).setParameter("from", from).setParameter("to", to)
			.setParameter("rejected", Status.NOT_ACCEPTED).setParameter("scope", scope).getResultList();
	}

	@Override
	public void insertWebhook(PayoutWebhookInbox webhook) {
		entities.persist(webhook);
		entities.flush();
	}

	@Override
	public boolean webhookExists(String eventId) {
		return entities.find(PayoutWebhookInbox.class, eventId) != null;
	}

	@Override
	public PayoutWebhookInbox lockWebhook(String eventId) {
		return entities.find(PayoutWebhookInbox.class, eventId, LockModeType.PESSIMISTIC_WRITE);
	}

	@Override
	public List<String> dueWebhookIds(Instant now, int limit) {
		return entities.createQuery("""
			SELECT i.eventId FROM PayoutWebhookInbox i
			WHERE i.processedAt IS NULL AND i.nextRetryAt <= :now ORDER BY i.nextRetryAt, i.eventId
			""", String.class).setParameter("now", now).setMaxResults(limit).getResultList();
	}

	@Override
	public void recordFinding(
		String kind, String reference, String providerId, LocalDate from, LocalDate to, Instant now
	) {
		String id = PayoutFinding.keyFor(kind, reference, providerId, from, to);
		PayoutFinding finding = entities.find(PayoutFinding.class, id, LockModeType.PESSIMISTIC_WRITE);
		if (finding == null) {
			entities.persist(new PayoutFinding(id, kind, reference, providerId, from, to, now));
		} else {
			finding.detectAgain(now);
		}
	}
}
