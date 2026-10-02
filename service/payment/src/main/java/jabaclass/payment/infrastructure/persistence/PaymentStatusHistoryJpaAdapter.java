package jabaclass.payment.infrastructure.persistence;

import java.time.Instant;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;
import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentCancellation;
import jabaclass.payment.domain.model.PaymentCancellationStatus;
import jabaclass.payment.domain.model.PaymentStatus;
import jabaclass.payment.domain.model.PaymentStatusChange;
import jabaclass.payment.domain.model.PaymentStatusChange.Reason;
import jabaclass.payment.domain.repository.PaymentStatusHistory;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class PaymentStatusHistoryJpaAdapter implements PaymentStatusHistory {

	private final EntityManager entityManager;

	@Override
	public void recordPayment(Payment payment, PaymentStatus previous, Reason reason, String evidence) {
		if (previous != payment.getStatus()) {
			entityManager.persist(new PaymentStatusChange(payment.getId(), null,
				previous == null ? null : previous.name(), payment.getStatus().name(), reason, evidence, Instant.now()));
		}
	}

	@Override
	public void recordCancellation(PaymentCancellation cancellation, PaymentCancellationStatus previous,
		Reason reason
	) {
		if (previous != cancellation.getStatus()) {
			entityManager.persist(new PaymentStatusChange(cancellation.getPaymentId(), cancellation.getId(),
				previous == null ? null : previous.name(), cancellation.getStatus().name(), reason, null, Instant.now()));
		}
	}
}
