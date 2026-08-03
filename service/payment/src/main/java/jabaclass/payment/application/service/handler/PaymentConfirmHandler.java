package jabaclass.payment.application.service.handler;

import java.time.LocalDateTime;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.payment.application.port.external.PaymentEventPort;
import jabaclass.payment.common.error.PaymentErrorCode;
import jabaclass.payment.common.error.PaymentException;
import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentStatus;
import jabaclass.payment.domain.repository.PaymentRepository;
import jabaclass.payment.presentation.dto.response.PaymentResponseDto;
import lombok.RequiredArgsConstructor;

/** 승인 결과와 후속 이벤트를 같은 트랜잭션으로 확정한다. */
@Component
@RequiredArgsConstructor
public class PaymentConfirmHandler {

	private final PaymentRepository paymentRepository;
	private final PaymentEventPort paymentEventPort;

	@Transactional
	public void beginConfirm(UUID paymentId, String paymentKey) {
		findPaymentOrThrow(paymentId).beginConfirm(paymentKey);
	}

	@Transactional
	public void onFailure(UUID paymentId) {
		Payment payment = findPaymentOrThrow(paymentId);
		if (payment.getStatus() == PaymentStatus.FAILED) {
			return;
		}

		payment.markFailed();
		paymentEventPort.failed(payment);
	}

	@Transactional
	public void unknown(UUID paymentId) {
		findPaymentOrThrow(paymentId).markUnknown();
	}

	@Transactional
	public PaymentResponseDto confirmed(UUID paymentId, String paymentKey, LocalDateTime approvedAt) {
		Payment payment = findPaymentOrThrow(paymentId);
		if (!payment.isDone()) {
			payment.markDone(paymentKey);
			payment.recordApprovedAt(approvedAt);
			paymentEventPort.completed(payment);
		}
		return PaymentResponseDto.from(payment);
	}

	@Transactional
	public PaymentResponseDto expire(UUID paymentId) {
		Payment payment = findPaymentOrThrow(paymentId);
		if (payment.getStatus() == PaymentStatus.READY) {
			payment.expire();
			paymentEventPort.expired(payment);
		}
		return PaymentResponseDto.from(payment);
	}

	private Payment findPaymentOrThrow(UUID paymentId) {
		return paymentRepository.findByIdForUpdate(paymentId)
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));
	}
}
