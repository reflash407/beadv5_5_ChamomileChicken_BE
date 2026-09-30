package jabaclass.payment.infrastructure.persistence;

import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Repository;

import jabaclass.payment.domain.model.PaymentCancellation;
import jabaclass.payment.domain.repository.PaymentCancellationRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class PaymentCancellationRepositoryAdapter implements PaymentCancellationRepository {

	private final PaymentCancellationJpaRepository paymentCancellationJpaRepository;

	@Override
	public PaymentCancellation save(PaymentCancellation refund) {
		return paymentCancellationJpaRepository.save(refund);
	}

	@Override
	public Optional<PaymentCancellation> findByOrderId(UUID orderId) {
		return paymentCancellationJpaRepository.findByOrderId(orderId);
	}

	@Override
	public Optional<PaymentCancellation> findById(UUID refundId) {
		return paymentCancellationJpaRepository.findById(refundId);
	}
}
