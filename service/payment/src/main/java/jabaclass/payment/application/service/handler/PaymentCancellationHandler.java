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
import jabaclass.payment.domain.repository.PaymentRepository;
import jabaclass.payment.domain.repository.PaymentCancellationRepository;
import jabaclass.payment.presentation.dto.response.InternalRefundResponseDto;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class PaymentCancellationHandler {

	private final PaymentRepository paymentRepository;
	private final PaymentCancellationRepository paymentCancellationRepository;
	private final PaymentEventPort paymentEventPort;

	@Transactional
	public PaymentCancellation prepare(
		UUID orderId,
		UUID paymentId,
		BigDecimal pgRefundAmount,
		UUID orderRefundId
	) {
		paymentRepository.findByIdForUpdate(paymentId).orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));
		PaymentCancellation refund =
			paymentCancellationRepository
				.findByOrderId(orderId)
				.orElseGet(
					() ->
						paymentCancellationRepository.save(
							PaymentCancellation.create(orderId, paymentId, pgRefundAmount)));
		if (!refund.getPaymentId().equals(paymentId)
			|| refund.getPgRefundAmount().compareTo(pgRefundAmount) != 0) {
			throw new PaymentException(PaymentErrorCode.INVALID_PAYMENT_AMOUNT);
		}

		refund.linkOrderRefund(orderRefundId);

		return refund;
	}

	@Transactional
	public PaymentCancellation unknown(UUID id, String error) {
		PaymentCancellation refund = paymentCancellationRepository.findById(id)
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.REFUND_NOT_FOUND));
		if (refund.getStatus() != PaymentCancellationStatus.COMPLETED) {
			refund.unknown(error);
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
		Payment payment =
			paymentRepository
				.findByIdForUpdate(paymentId)
				.orElseThrow(
					() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));
		PaymentCancellation refund =
			paymentCancellationRepository
				.findById(refundId)
				.orElseThrow(() -> new PaymentException(PaymentErrorCode.REFUND_NOT_FOUND));
		if (refund.getStatus() != PaymentCancellationStatus.COMPLETED) {
			LocalDateTime processedAt = at == null ? LocalDateTime.now(ZoneOffset.UTC) : at;
			refund.recordTransaction(transactionKey);
			payment.markCancelled(refundId, refund.getPgRefundAmount(), processedAt);
			refund.complete(processedAt);
			// PaymentCancellation 완료·Payment 변경·이벤트 저장은 함께 커밋한다. PG 0원 취소도 생략하지 않는다.
			paymentEventPort.refunded(payment, refund);
		}
		return new InternalRefundResponseDto(
			refund.getId(),
			payment.getId(),
			refund.getPgRefundAmount(),
			refund.getProcessedAt()
		);
	}
}
