package jabaclass.payment.application.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.payment.application.port.external.OrderPort;
import jabaclass.payment.application.port.external.PaymentEventPort;
import jabaclass.payment.application.port.external.PaymentGatewayPort;
import jabaclass.payment.application.service.handler.PaymentConfirmHandler;
import jabaclass.payment.application.usecase.PaymentUseCase;
import jabaclass.payment.common.error.PaymentErrorCode;
import jabaclass.payment.common.error.PaymentException;
import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentMethod;
import jabaclass.payment.domain.model.PaymentStatus;
import jabaclass.payment.domain.model.PaymentStatusChange.Reason;
import jabaclass.payment.domain.repository.PaymentRepository;
import jabaclass.payment.domain.repository.PaymentStatusHistory;
import jabaclass.payment.presentation.dto.request.ConfirmPaymentRequestDto;
import jabaclass.payment.presentation.dto.request.InternalRefundRequestDto;
import jabaclass.payment.presentation.dto.request.PreparePaymentRequestDto;
import jabaclass.payment.presentation.dto.response.InternalRefundResponseDto;
import jabaclass.payment.presentation.dto.response.PaymentResponseDto;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PaymentService implements PaymentUseCase {

	private final PaymentRepository paymentRepository;
	private final PaymentGatewayPort paymentGatewayPort;
	private final OrderPort orderPort;
	private final PaymentEventPort paymentEventPort;
	private final PaymentConfirmHandler paymentConfirmHandler;
	private final PaymentCancellationService paymentCancellationService;
	private final PaymentReconciliationService paymentReconciliationService;
	private final PaymentStatusHistory history;

	@Override
	@Transactional
	public PaymentResponseDto create(PreparePaymentRequestDto request) {
		if (request == null || request.orderId() == null || request.pgAmount() == null
			|| request.pgAmount().signum() < 0) {
			throw new PaymentException(PaymentErrorCode.INVALID_AMOUNT);
		}

		requirePgInteger(request.pgAmount());
		if (request.paymentDeadline() != null && !Instant.now().isBefore(request.paymentDeadline())) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_INVALID_STATUS);
		}

		PaymentMethod method = request.paymentMethod();

		return paymentRepository.findByOrderId(request.orderId()).map(payment -> {
			if (payment.getStatus() == PaymentStatus.EXPIRED || payment.getStatus() == PaymentStatus.FAILED
				|| payment.getStatus() == PaymentStatus.CANCELLED) {
				throw new PaymentException(PaymentErrorCode.PAYMENT_INVALID_STATUS);
			}

			if (payment.getPgAmount().compareTo(request.pgAmount()) != 0 || payment.getPaymentMethod() != method) {
				throw new PaymentException(PaymentErrorCode.INVALID_PAYMENT_AMOUNT);
			}

			return PaymentResponseDto.from(payment);
		}).orElseGet(() -> createNew(request, method));
	}

	private PaymentResponseDto createNew(PreparePaymentRequestDto request, PaymentMethod method) {
		Payment payment = paymentRepository.save(
			Payment.create(
				request.orderId(),
				method,
				request.pgAmount(),
				request.paymentDeadline()
			));
		Reason reason = payment.isDone() ? Reason.PAID_WITHOUT_PG : Reason.PAYMENT_PREPARED;
		history.recordPayment(payment, null, reason, null);
		if (payment.getPgAmount().signum() == 0) {
			paymentEventPort.completed(payment);
		}
		return PaymentResponseDto.from(payment);
	}

	@Override
	public PaymentResponseDto confirm(UUID userId, ConfirmPaymentRequestDto request) {
		Payment payment = paymentRepository.findByOrderId(request.orderId())
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND));
		if (payment.getPgAmount().compareTo(BigDecimal.valueOf(request.amount())) != 0) {
			throw new PaymentException(PaymentErrorCode.INVALID_PAYMENT_AMOUNT);
		}

		if (!orderPort.validateOrder(
			payment.getOrderId(),
			payment.getId(),
			userId,
			payment.getPgAmount()
		)) {
			throw new PaymentException(PaymentErrorCode.ORDER_VALIDATION_FAILED);
		}

		if (payment.isDone()) {
			return PaymentResponseDto.from(payment);
		}

		if (payment.getStatus() != PaymentStatus.READY && payment.getStatus() != PaymentStatus.CONFIRMING
			&& payment.getStatus() != PaymentStatus.UNKNOWN) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_INVALID_STATUS);
		}

		paymentConfirmHandler.beginConfirm(payment.getId(), request.paymentKey());

		try {
			paymentGatewayPort.confirm(request.paymentKey(), payment.getOrderId().toString(), request.amount());
		} catch (Exception exception) {
			paymentConfirmHandler.unknown(payment.getId(), Reason.APPROVAL_RESPONSE_UNCERTAIN);

			return recoverApproval(payment.getId(), exception);
		}

		paymentConfirmHandler.unknown(payment.getId(), Reason.PG_CONFIRMATION_PENDING);

		return recoverApproval(payment.getId(), null);
	}

	private PaymentResponseDto recoverApproval(UUID paymentId, Exception cause) {
		PaymentResponseDto observed;

		try {
			observed = paymentReconciliationService.reconcile(paymentId);
		} catch (Exception lookupFailure) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_CONFIRM_PENDING, lookupFailure);
		}

		if (observed.status() == PaymentStatus.PAID) {
			return observed;
		}

		if (observed.status() == PaymentStatus.FAILED) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_CONFIRM_FAILED, cause);
		}

		throw new PaymentException(PaymentErrorCode.PAYMENT_CONFIRM_PENDING, cause);
	}

	@Override
	public InternalRefundResponseDto cancel(InternalRefundRequestDto request) {
		return paymentCancellationService.cancel(request);
	}

	public PaymentResponseDto reconcile(UUID paymentId) {
		return paymentReconciliationService.reconcile(paymentId);
	}

	public PaymentResponseDto getByOrderId(UUID orderId) {
		return PaymentResponseDto.from(paymentRepository.findByOrderId(orderId)
			.orElseThrow(() -> new PaymentException(PaymentErrorCode.PAYMENT_NOT_FOUND)));
	}

	@Transactional
	public PaymentResponseDto closeOrder(PreparePaymentRequestDto request) {
		if (request.paymentDeadline() == null || Instant.now().isBefore(request.paymentDeadline())) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_INVALID_STATUS);
		}

		Optional<Payment> existing = paymentRepository.findByOrderId(request.orderId());
		if (existing.isEmpty()) {
			Payment payment = paymentRepository.save(
				Payment.expired(request.orderId(), request.pgAmount(), request.paymentDeadline()));
			history.recordPayment(payment, null, Reason.PAYMENT_DEADLINE_PASSED, null);
			return PaymentResponseDto.from(payment);
		}

		return paymentConfirmHandler.expire(existing.get().getId());
	}

	private void requirePgInteger(BigDecimal amount) {
		try {
			amount.intValueExact();
		} catch (ArithmeticException exception) {
			throw new PaymentException(PaymentErrorCode.INVALID_PAYMENT_AMOUNT, exception);
		}
	}
}
