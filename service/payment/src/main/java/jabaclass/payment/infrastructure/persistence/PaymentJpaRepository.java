package jabaclass.payment.infrastructure.persistence;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentStatus;

public interface PaymentJpaRepository extends JpaRepository<Payment, UUID> {
	@org.springframework.data.jpa.repository.Lock(
		jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
	@org.springframework.data.jpa.repository.Query("select p from Payment p where p.id = :id")
	java.util.Optional<Payment> findByIdForUpdate(UUID id);

	java.util.Optional<Payment> findByPaymentKey(String paymentKey);

	List<Payment> findByStatusIn(java.util.Collection<PaymentStatus> statuses);

	java.util.Optional<Payment> findByOrderId(UUID orderId);

	List<Payment> findByStatusAndCreatedAtBefore(PaymentStatus status, LocalDateTime threshold);
}
