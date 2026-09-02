package jabaclass.tosspayoutmock.infrastructure.persistence;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

import jabaclass.tosspayoutmock.domain.model.payout.MockPayout;
import jabaclass.tosspayoutmock.domain.model.payout.MockPayoutSubmission;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;

@Repository
@Profile("!payout-benchmark")
@RequiredArgsConstructor
public class MockTossPayoutStore {

	private final EntityManager entities;

	public MockPayoutSubmission submission(String key) {
		return entities.find(MockPayoutSubmission.class, key);
	}

	public void saveSubmission(MockPayoutSubmission row, List<MockPayout> payouts) {
		entities.persist(row);
		entities.flush();
		for (MockPayout payout : payouts) {
			entities.persist(payout);
		}
	}

	public boolean referencesExist(List<String> refs) {
		return !entities.createQuery("SELECT p.sequence FROM MockPayout p WHERE p.refPayoutId IN :refs", Long.class)
			.setParameter("refs", refs).setMaxResults(1).getResultList().isEmpty();
	}

	public MockPayout find(String id) {
		return entities.createQuery("SELECT p FROM MockPayout p WHERE p.providerId = :id", MockPayout.class)
			.setParameter("id", id).getSingleResultOrNull();
	}

	public List<MockPayout> page(LocalDate from, LocalDate to, long after, int limit) {
		return entities.createQuery("""
			SELECT p FROM MockPayout p WHERE p.sequence > :after AND p.payoutDate BETWEEN :from AND :to ORDER BY p.sequence
			""", MockPayout.class).setParameter("after", after).setParameter("from", from).setParameter("to", to)
			.setMaxResults(limit).getResultList();
	}

	public List<MockPayout> dueTransitions(Instant now) {
		return entities.createQuery("""
			SELECT p FROM MockPayout p WHERE p.nextTransitionAt <= :now ORDER BY p.nextTransitionAt
			""", MockPayout.class).setParameter("now", now).setMaxResults(1000)
			.setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
	}

	public List<MockPayout> dueWebhooks(Instant now) {
		return entities.createQuery("SELECT p FROM MockPayout p WHERE p.nextWebhookAt <= :now ORDER BY p.nextWebhookAt",
			MockPayout.class).setParameter("now", now).setMaxResults(100)
			.setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList();
	}

	public MockPayout lock(long sequence) {
		return entities.find(MockPayout.class, sequence, LockModeType.PESSIMISTIC_WRITE);
	}
}
