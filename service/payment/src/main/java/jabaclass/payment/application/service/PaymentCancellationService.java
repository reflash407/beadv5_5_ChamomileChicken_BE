package jabaclass.payment.application.service;

import java.math.BigDecimal;
import java.time.Instant;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.payment.application.port.external.GatewayCancellationResult;
import jabaclass.payment.application.port.external.GatewayPaymentResult;
import jabaclass.payment.application.port.external.PaymentGatewayPort;
import jabaclass.payment.application.port.external.PaymentGatewayRejectedException;
import jabaclass.payment.application.service.handler.PaymentCancellationHandler;
import jabaclass.payment.common.error.PaymentErrorCode;
import jabaclass.payment.common.error.PaymentException;
import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentStatus;
import jabaclass.payment.domain.model.PaymentCancellation;
import jabaclass.payment.domain.model.PaymentCancellationStatus;
import jabaclass.payment.domain.repository.PaymentRepository;
import jabaclass.payment.presentation.dto.request.InternalRefundRequestDto;
import jabaclass.payment.presentation.dto.response.InternalRefundResponseDto;
import lombok.RequiredArgsConstructor;

/** 주문이 확정한 PG 취소를 실행하고 원거래를 조회해 결과를 확정한다. */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class PaymentCancellationService {

	private final PaymentRepository paymentRepository;
	private final PaymentGatewayPort paymentGatewayPort;
	private final PaymentCancellationHandler paymentCancellationHandler;

	public InternalRefundResponseDto cancel(InternalRefundRequestDto request) {
		Payment payment = paymentRepository.findById(request.paymentId())
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));
		BigDecimal amount = request.pgRefundAmount();
		validateRequest(payment, request);
		PaymentCancellation cancellation = paymentCancellationHandler.prepare(
			request.orderId(),
			payment.getId(),
			amount,
			request.orderRefundId()
		);
		if (cancellation.getStatus() == PaymentCancellationStatus.COMPLETED
			|| cancellation.getStatus() == PaymentCancellationStatus.FAILED) {
			return cancellationResponse(cancellation);
		}

		if (amount.signum() == 0) {
			return paymentCancellationHandler.onSuccess(payment.getId(), cancellation.getId());
		}

		try {
			if (cancellation.getStatus() == PaymentCancellationStatus.UNKNOWN
				|| !cancellation.canSendAt(Instant.now())) {
				InternalRefundResponseDto completed = findCancellation(payment, cancellation);
				if (completed != null) {
					return completed;
				}
			}

			if (!cancellation.canSendAt(Instant.now())) {
				if (cancellation.getStatus() == PaymentCancellationStatus.PENDING) {
					cancellation = paymentCancellationHandler.unknown(
						cancellation.getPaymentId(), cancellation.getId(), "PG 취소 자동 재전송 기한 경과"
					);
				}
				return cancellationResponse(cancellation);
			}

			paymentGatewayPort.refund(payment.getPaymentKey(), amount.intValueExact(), cancellation.getId().toString());
			InternalRefundResponseDto completed = findCancellation(payment, cancellation);
			if (completed != null) {
				return completed;
			}

			return awaitingResult(cancellation, "PG 취소 결과 확인 중");
		} catch (PaymentGatewayRejectedException exception) {
			return reconcileRejection(payment, cancellation, exception);
		} catch (RuntimeException exception) {
			return awaitingResult(cancellation, exception.getMessage());
		}
	}

	private InternalRefundResponseDto reconcileRejection(
		Payment payment,
		PaymentCancellation cancellation,
		PaymentGatewayRejectedException rejection
	) {
		// 거절을 받았더라도 앞선 요청의 취소 결과를 원거래에서 확인한다.
		try {
			InternalRefundResponseDto completed = findCancellation(payment, cancellation);
			if (completed != null) {
				return completed;
			}
		} catch (RuntimeException lookupFailure) {
			return awaitingResult(cancellation, lookupFailure.getMessage());
		}
		return awaitingResult(cancellation, rejection.getMessage());
	}

	private InternalRefundResponseDto awaitingResult(PaymentCancellation cancellation, String error) {
		return cancellationResponse(paymentCancellationHandler.unknown(
			cancellation.getPaymentId(), cancellation.getId(), error));
	}

	private void validateRequest(Payment payment, InternalRefundRequestDto request) {
		BigDecimal amount = request.pgRefundAmount();
		if (request.orderId() == null || request.orderRefundId() == null
			|| !request.orderId().equals(payment.getOrderId()) || amount == null || amount.signum() < 0
			|| amount.compareTo(payment.getPgAmount()) > 0) {
			throw new PaymentException(PaymentErrorCode.INVALID_PAYMENT_AMOUNT);
		}

		try {
			amount.intValueExact();
		} catch (ArithmeticException exception) {
			throw new PaymentException(PaymentErrorCode.INVALID_PAYMENT_AMOUNT, exception);
		}

		if (payment.getStatus() != PaymentStatus.PAID && payment.getStatus() != PaymentStatus.CANCELLED) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_NOT_COMPLETED);
		}
	}

	private InternalRefundResponseDto findCancellation(Payment payment, PaymentCancellation pending) {
		GatewayPaymentResult result = paymentGatewayPort.lookup(payment.getPaymentKey());
		if (result == null || !payment.getOrderId().toString().equals(result.orderId())
			|| !payment.getPaymentKey().equals(result.paymentKey())
			|| payment.getPgAmount().compareTo(result.totalAmount()) != 0) {
			throw new PaymentException(PaymentErrorCode.PG_PAYMENT_MISMATCH);
		}

		for (GatewayCancellationResult cancellation : result.cancellations()) {
			if (("order refund:" + pending.getId()).equals(cancellation.reason())
				&& "DONE".equals(cancellation.status())
				&& cancellation.amount().compareTo(pending.getPgRefundAmount()) == 0) {
				return paymentCancellationHandler.complete(
					payment.getId(),
					pending.getId(),
					cancellation.canceledAt(),
					cancellation.transactionKey()
				);
			}
		}
		return null;
	}

	private InternalRefundResponseDto cancellationResponse(PaymentCancellation cancellation) {
		return new InternalRefundResponseDto(
			cancellation.getId(),
			cancellation.getPaymentId(),
			cancellation.getPgRefundAmount(),
			cancellation.getProcessedAt(),
			cancellation.getStatus().name()
		);
	}
}
