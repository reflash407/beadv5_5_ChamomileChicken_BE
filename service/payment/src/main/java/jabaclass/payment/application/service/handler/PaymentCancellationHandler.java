package jabaclass.payment.application.service.handler;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.payment.application.port.external.PaymentEventPort;
import jabaclass.payment.common.error.PaymentErrorCode;
import jabaclass.payment.common.error.PaymentException;
import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentCancellation;
import jabaclass.payment.domain.model.PaymentCancellationStatus;
import jabaclass.payment.domain.model.PaymentStatus;
import jabaclass.payment.domain.model.PaymentStatusChange.Reason;
import jabaclass.payment.domain.repository.PaymentRepository;
import jabaclass.payment.domain.repository.PaymentCancellationRepository;
import jabaclass.payment.domain.repository.PaymentStatusHistory;
import jabaclass.payment.presentation.dto.response.InternalRefundResponseDto;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class PaymentCancellationHandler {

	private final PaymentRepository paymentRepository;
	private final PaymentCancellationRepository paymentCancellationRepository;
	private final PaymentEventPort paymentEventPort;
	private final PaymentStatusHistory history;

	@Transactional
	public PaymentCancellation prepare(
		UUID orderId,
		UUID paymentId,
		BigDecimal pgRefundAmount,
		UUID orderRefundId
	) {
		lockPayment(paymentId);
		PaymentCancellation refund = paymentCancellationRepository.findByOrderId(orderId).orElseGet(() -> {
			PaymentCancellation created = paymentCancellationRepository.save(
				PaymentCancellation.create(orderId, paymentId, pgRefundAmount));
			history.recordCancellation(created, null, Reason.CANCELLATION_REQUESTED);
			return created;
		});
		if (!refund.getPaymentId().equals(paymentId)
			|| refund.getPgRefundAmount().compareTo(pgRefundAmount) != 0) {
			throw new PaymentException(PaymentErrorCode.INVALID_PAYMENT_AMOUNT);
		}

		refund.linkOrderRefund(orderRefundId);

		return refund;
	}

	@Transactional
	public PaymentCancellation unknown(UUID paymentId, UUID refundId, String error) {
		lockPayment(paymentId);
		PaymentCancellation refund = findCancellation(paymentId, refundId);
		PaymentCancellationStatus previous = refund.getStatus();
		if (previous == PaymentCancellationStatus.PENDING || previous == PaymentCancellationStatus.UNKNOWN) {
			refund.unknown(error);
			history.recordCancellation(refund, previous, Reason.PG_CANCELLATION_PENDING);
		}
		return refund;
	}

	@Transactional
	public InternalRefundResponseDto onSuccess(UUID paymentId, UUID refundId) {
		return complete(
			paymentId,
			refundId,
			LocalDateTime.now(ZoneOffset.UTC),
			null
		);
	}

	@Transactional
	public InternalRefundResponseDto complete(
		UUID paymentId,
		UUID refundId,
		LocalDateTime at,
		String transactionKey
	) {
		Payment payment = lockPayment(paymentId);
		PaymentCancellation refund = findCancellation(paymentId, refundId);
		if (refund.getStatus() != PaymentCancellationStatus.COMPLETED) {
			PaymentStatus previousPayment = payment.getStatus();
			PaymentCancellationStatus previousCancellation = refund.getStatus();
			LocalDateTime processedAt = at == null ? LocalDateTime.now(ZoneOffset.UTC) : at;
			refund.recordTransaction(transactionKey);
			payment.markCancelled(refundId, refund.getPgRefundAmount(), processedAt);
			refund.complete(processedAt);
			Reason reason = refund.getPgRefundAmount().signum() == 0
				? Reason.CANCELLED_WITHOUT_PG : Reason.PG_CANCELLATION_CONFIRMED;
			history.recordPayment(payment, previousPayment, reason, null);
			history.recordCancellation(refund, previousCancellation, reason);
			paymentEventPort.refunded(payment, refund);
		}
		return new InternalRefundResponseDto(
			refund.getId(),
			payment.getId(),
			refund.getPgRefundAmount(),
			refund.getProcessedAt()
		);
	}

	private Payment lockPayment(UUID paymentId) {
		return paymentRepository.findByIdForUpdate(paymentId)
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));
	}

	private PaymentCancellation findCancellation(UUID paymentId, UUID refundId) {
		return paymentCancellationRepository.findById(refundId)
			.filter(refund -> refund.getPaymentId().equals(paymentId))
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.REFUND_NOT_FOUND));
	}
}
