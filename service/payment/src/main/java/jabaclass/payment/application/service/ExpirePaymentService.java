package jabaclass.payment.application.service;

import java.time.Instant;
import java.time.LocalDateTime;

import org.springframework.stereotype.Service;

import jabaclass.payment.application.service.handler.PaymentConfirmHandler;
import jabaclass.payment.application.usecase.ExpirePaymentUseCase;
import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentStatus;
import jabaclass.payment.domain.repository.PaymentRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class ExpirePaymentService implements ExpirePaymentUseCase {

	private final PaymentRepository paymentRepository;
	private final PaymentConfirmHandler handler;

	public void execute() {
		for (Payment payment :
			paymentRepository.findByStatusAndCreatedAtBefore(
				PaymentStatus.READY, LocalDateTime.now())) {
			boolean expired =
				payment.getPaymentDeadline() == null
					? payment.getCreatedAt().isBefore(LocalDateTime.now().minusMinutes(10))
					: !Instant.now().isBefore(payment.getPaymentDeadline());
			if (expired) {
				handler.expire(payment.getId());
			}
		}
	}
}
