package jabaclass.payment.application.service;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.payment.common.error.PaymentErrorCode;
import jabaclass.payment.common.error.PaymentException;
import jabaclass.payment.application.port.external.GatewayPaymentResult;
import jabaclass.payment.application.port.external.PaymentGatewayPort;
import jabaclass.payment.application.service.handler.PaymentConfirmHandler;
import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentStatus;
import jabaclass.payment.domain.repository.PaymentRepository;
import jabaclass.payment.presentation.dto.response.PaymentResponseDto;
import lombok.RequiredArgsConstructor;

/** 불명확한 PG 승인 결과를 원거래 조회로 확정한다. 외부 조회 중 DB TX를 유지하지 않는다. */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class PaymentReconciliationService {

	private final PaymentRepository paymentRepository;
	private final PaymentGatewayPort paymentGatewayPort;
	private final PaymentConfirmHandler paymentConfirmHandler;

	public PaymentResponseDto reconcile(UUID paymentId) {
		Payment payment = paymentRepository.findById(paymentId).orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));
		if (payment.isDone() || payment.getStatus() == PaymentStatus.CANCELLED) {
			return PaymentResponseDto.from(payment);
		}

		GatewayPaymentResult result = paymentGatewayPort.lookup(payment.getPaymentKey());
		if (result == null || !payment.getOrderId().toString().equals(result.orderId())
			|| payment.getPgAmount().compareTo(result.totalAmount()) != 0
			|| !payment.getPaymentKey().equals(result.paymentKey())) {
			throw new PaymentException(PaymentErrorCode.PG_PAYMENT_MISMATCH);
		}

		if ("DONE".equals(result.status())) {
			return paymentConfirmHandler.confirmed(paymentId, result.paymentKey(), result.approvedAt());
		}

		if ("ABORTED".equals(result.status()) || "EXPIRED".equals(result.status())) {
			paymentConfirmHandler.onFailure(paymentId, result.status());
		}
		return PaymentResponseDto.from(paymentRepository.findById(paymentId).orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND)));
	}

	public void reconcileByPaymentKey(String paymentKey) {
		paymentRepository.findByPaymentKey(paymentKey).ifPresent(payment -> reconcile(payment.getId()));
	}
}
