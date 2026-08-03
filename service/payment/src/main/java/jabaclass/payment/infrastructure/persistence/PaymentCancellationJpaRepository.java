package jabaclass.payment.infrastructure.persistence;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import jabaclass.payment.domain.model.PaymentCancellation;

public interface PaymentCancellationJpaRepository extends JpaRepository<PaymentCancellation, UUID> {
	java.util.List<PaymentCancellation> findByStatusIn(
		java.util.Collection<jabaclass.payment.domain.model.PaymentCancellationStatus> statuses);

	Optional<PaymentCancellation> findByOrderId(UUID orderId);
}
