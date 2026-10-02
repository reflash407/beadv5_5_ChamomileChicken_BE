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
import jabaclass.payment.domain.model.PaymentStatusChange.Reason;
import jabaclass.payment.domain.repository.PaymentRepository;
import jabaclass.payment.domain.repository.PaymentStatusHistory;
import jabaclass.payment.presentation.dto.response.PaymentResponseDto;
import lombok.RequiredArgsConstructor;

/** 승인 결과와 후속 이벤트를 같은 트랜잭션으로 확정한다. */
@Component
@RequiredArgsConstructor
public class PaymentConfirmHandler {

	private final PaymentRepository paymentRepository;
	private final PaymentEventPort paymentEventPort;
	private final PaymentStatusHistory history;

	@Transactional
	public void beginConfirm(UUID paymentId, String paymentKey) {
		Payment payment = findPaymentOrThrow(paymentId);
		PaymentStatus previous = payment.getStatus();
		payment.beginConfirm(paymentKey);
		history.recordPayment(payment, previous, Reason.APPROVAL_REQUESTED, null);
	}

	@Transactional
	public void onFailure(UUID paymentId, String providerStatus) {
		Payment payment = findPaymentOrThrow(paymentId);
		PaymentStatus previous = payment.getStatus();
		if (previous == PaymentStatus.FAILED || previous == PaymentStatus.PAID
			|| previous == PaymentStatus.CANCELLED || previous == PaymentStatus.EXPIRED) {
			return;
		}

		payment.markFailed();
		history.recordPayment(payment, previous, Reason.PG_STATUS_CONFIRMED, providerStatus);
		paymentEventPort.failed(payment);
	}

	@Transactional
	public void unknown(UUID paymentId, Reason reason) {
		Payment payment = findPaymentOrThrow(paymentId);
		PaymentStatus previous = payment.getStatus();
		payment.markUnknown();
		history.recordPayment(payment, previous, reason, null);
	}

	@Transactional
	public PaymentResponseDto confirmed(UUID paymentId, String paymentKey, LocalDateTime approvedAt) {
		Payment payment = findPaymentOrThrow(paymentId);
		if (!payment.isDone()) {
			PaymentStatus previous = payment.getStatus();
			payment.markDone(paymentKey);
			payment.recordApprovedAt(approvedAt);
			history.recordPayment(payment, previous, Reason.PG_STATUS_CONFIRMED, "DONE");
			paymentEventPort.completed(payment);
		}
		return PaymentResponseDto.from(payment);
	}

	@Transactional
	public PaymentResponseDto expire(UUID paymentId) {
		Payment payment = findPaymentOrThrow(paymentId);
		if (payment.getStatus() == PaymentStatus.READY) {
			payment.expire();
			history.recordPayment(payment, PaymentStatus.READY, Reason.PAYMENT_DEADLINE_PASSED, null);
			paymentEventPort.expired(payment);
		}
		return PaymentResponseDto.from(payment);
	}

	private Payment findPaymentOrThrow(UUID paymentId) {
		return paymentRepository.findByIdForUpdate(paymentId)
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));
	}
}
