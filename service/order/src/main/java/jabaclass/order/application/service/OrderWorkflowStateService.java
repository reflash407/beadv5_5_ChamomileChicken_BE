package jabaclass.order.application.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.order.application.dto.PaymentCompletedEvent;
import jabaclass.order.application.dto.PaymentPrepareResponseDto;
import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.application.exception.OrderResourceRejectedException;
import jabaclass.order.application.port.external.OrderEventPort;
import jabaclass.order.application.port.external.OrderEventReceiptPort;
import jabaclass.order.common.error.BusinessException;
import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderPriceSnapshot;
import jabaclass.order.domain.model.OrderStatus;
import jabaclass.order.domain.repository.OrderRepository;
import jabaclass.order.presentation.dto.request.CreateOrderRequestDto;
import lombok.RequiredArgsConstructor;

/** 주문 준비·결제 결과의 로컬 전이만 담당한다. 원격 호출과 전송 형식은 포트에 위임한다. */
@Service
@RequiredArgsConstructor
@Transactional
public class OrderWorkflowStateService {

	private final OrderRepository orderRepository;
	private final OrderEventPort orderEventPort;
	private final OrderEventReceiptPort orderEventReceiptPort;

	@Value("${order.payment-timeout-seconds:600}")
	private long paymentTimeoutSeconds = 600;

	@Transactional(readOnly = true)
	public Order get(UUID orderId) {
		return orderRepository.findById(orderId)
			.orElseThrow(() -> new BusinessException(OrderErrorCode.ORDER_NOT_FOUND));
	}

	public Order begin(UUID userId, CreateOrderRequestDto request, String fingerprint) {
		Optional<Order> existing = orderRepository.findByUserIdAndRequestKey(userId, request.requestKey());
		if (existing.isPresent()) {
			Order order = existing.get();
			BigDecimal approvedPgAmount = order.getExpectedPgAmount() == null
				? order.getPgAmount() : order.getExpectedPgAmount();
			if (!fingerprint.equals(order.getRequestFingerprint())
				|| (approvedPgAmount != null && approvedPgAmount.compareTo(request.expectedPgAmount()) != 0)) {
				throw new BusinessException(OrderErrorCode.ORDER_REQUEST_KEY_CONFLICT);
			}

			return order;
		}

		return orderRepository.save(Order.pending(
			userId,
			request.productId(),
			request.productScheduleId(),
			request.quantity(),
			request.productPrice(),
			request.expectedPgAmount(),
			request.depositAmount(),
			request.paymentMethod(),
			request.requestKey(),
			fingerprint,
			Instant.now().plusSeconds(paymentTimeoutSeconds)
		));
	}

	public Order quote(UUID orderId, OrderPriceSnapshot price) {
		Order order = lock(orderId);
		if (Instant.now().isBefore(order.getPaymentDeadline())) {
			order.quote(price);
		}
		return order;
	}

	public Order observePayment(UUID orderId, PaymentPrepareResponseDto payment) {
		Order order = lock(orderId);
		if (!order.isPending()) {
			return order;
		}

		if (payment == null || !orderId.equals(payment.orderId()) || payment.status() == null
			|| (!"EXPIRED".equals(payment.status()) && !matchesPaymentAmount(order, payment.pgAmount()))) {
			throw new BusinessException(OrderErrorCode.EXTERNAL_PAYMENT_ERROR);
		}

		order.attachPayment(payment.paymentId());
		switch (payment.status()) {
			case "PAID" -> completePayment(order, payment.paidAt());
			case "FAILED", "EXPIRED" -> endPayment(order, "EXPIRED".equals(payment.status()));
			case "READY", "CONFIRMING", "UNKNOWN" -> order.observePayment(payment.status());
			default -> throw new BusinessException(OrderErrorCode.EXTERNAL_PAYMENT_ERROR);
		}
		return order;
	}

	public Order retry(UUID orderId, Exception error) {
		Order order = lock(orderId);
		order.retryLater(error.getMessage());
		return order;
	}

	public void success(PaymentCompletedEvent event) {
		if (orderEventReceiptPort.isProcessed(event.eventId())) {
			return;
		}

		Order order = lock(event.orderId());
		order.validatePaymentId(event.paymentId());
		if (event.pgAmount() != null && !matchesPaymentAmount(order, event.pgAmount())) {
			throw new BusinessException(OrderErrorCode.ORDER_PAYMENT_EVENT_INVALID);
		}

		if (order.getStatus() != OrderStatus.PAID) {
			order.attachPayment(event.paymentId());
			completePayment(order, event.occurredAt());
		}
		orderEventReceiptPort.markProcessed(event.eventId());
	}

	private void completePayment(Order order, LocalDateTime paidAt) {
		order.pay(paidAt);
		order.observePayment("PAID");
		order.clearError();
		orderEventPort.paymentCompleted(order);
		orderEventPort.confirmResources(order);
		orderEventPort.orderCompleted(order);
	}

	public void compensateEvent(UUID eventId, UUID orderId, UUID paymentId, boolean expired) {
		if (orderEventReceiptPort.isProcessed(eventId)) {
			return;
		}

		Order order = lock(orderId);
		order.validatePaymentId(paymentId);
		if (order.isPending()) {
			order.attachPayment(paymentId);
			endPayment(order, expired);
		}
		orderEventReceiptPort.markProcessed(eventId);
	}

	private void endPayment(Order order, boolean expired) {
		order.compensate(expired);
		order.observePayment(expired ? "EXPIRED" : "FAILED");
		order.clearError();
		if (order.getPgAmount() != null) {
			// 확보 응답이 유실됐더라도 동일 주문 키로 해제 명령을 남긴다.
			orderEventPort.releaseResources(order);
		}
	}

	public Order rejectPreparation(UUID orderId, OrderResourceRejectedException rejection, boolean pricePending) {
		Order order = lock(orderId);
		if (!order.isPending() || order.getPaymentId() != null
			|| !Instant.now().isBefore(order.getPaymentDeadline())
			|| (pricePending && order.getPgAmount() != null)) {
			return order;
		}

		order.rejectPreparation(rejection.getErrorCode().toString());
		if (order.getPgAmount() != null) {
			orderEventPort.releaseResources(order);
		}
		return order;
	}

	private boolean matchesPaymentAmount(Order order, BigDecimal amount) {
		return order.getPgAmount() != null && amount != null && order.getPgAmount().compareTo(amount) == 0;
	}

	private Order lock(UUID orderId) {
		return orderRepository.findByIdForUpdate(orderId)
			.orElseThrow(() -> new BusinessException(OrderErrorCode.ORDER_NOT_FOUND));
	}
}
