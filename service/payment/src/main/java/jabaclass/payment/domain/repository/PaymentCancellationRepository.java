package jabaclass.payment.domain.repository;

import java.util.Optional;
import java.util.UUID;

import jabaclass.payment.domain.model.PaymentCancellation;

public interface PaymentCancellationRepository {
	PaymentCancellation save(PaymentCancellation refund);

	Optional<PaymentCancellation> findByOrderId(UUID orderId);

	Optional<PaymentCancellation> findById(UUID refundId);
}
