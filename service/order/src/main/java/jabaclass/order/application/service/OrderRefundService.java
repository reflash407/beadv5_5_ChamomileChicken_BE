package jabaclass.order.application.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.order.common.error.BusinessException;
import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.application.dto.InternalRefundResponseDto;
import jabaclass.order.application.dto.PaymentRefundCompletedEvent;
import jabaclass.order.application.port.external.OrderEventPort;
import jabaclass.order.application.port.external.OrderEventReceiptPort;
import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderRefund;
import jabaclass.order.domain.model.RefundPolicy;
import jabaclass.order.domain.repository.OrderRefundRepository;
import jabaclass.order.domain.repository.OrderRepository;
import lombok.RequiredArgsConstructor;

/** 취소 정책·금액 고정과 PG 환불 결과의 주문 반영을 담당한다. */
@Service
@RequiredArgsConstructor
@Transactional
public class OrderRefundService {

	private final OrderRepository orderRepository;
	private final OrderRefundRepository orderRefundRepository;
	private final OrderEventPort orderEventPort;
	private final OrderEventReceiptPort orderEventReceiptPort;

	public OrderRefund beginCancellation(UUID orderId, UUID userId) {
		Order order = lock(orderId);
		if (!order.isOwnedBy(userId)) {
			throw new BusinessException(OrderErrorCode.ORDER_ACCESS_DENIED);
		}

		Optional<OrderRefund> existing = orderRefundRepository.findByOrderId(orderId);
		if (existing.isPresent()) {
			return existing.get();
		}

		if (!order.canCancel()) {
			throw new BusinessException(OrderErrorCode.ORDER_CANCELLATION_STATE_CONFLICT);
		}

		LocalDate classDate = order.getClassStartAt().toLocalDate();
		long remainingDays = ChronoUnit.DAYS.between(LocalDate.now(ZoneId.of("Asia/Seoul")), classDate);
		BigDecimal refundRate = RefundPolicy.rateOf(remainingDays);
		if (refundRate.signum() == 0) {
			throw new BusinessException(OrderErrorCode.ORDER_REFUND_POLICY_CONFLICT);
		}

		OrderRefund cancellation = OrderRefund.create(order, refundRate);
		cancellation.snapshotClassDate(classDate);

		return orderRefundRepository.save(cancellation);
	}

	/** HTTP 응답으로는 확정 거절만 반영하고 완료는 PG 환불 완료 이벤트로 확정한다. */
	public void refundRequested(UUID orderId, InternalRefundResponseDto response) {
		Order order = lock(orderId);
		OrderRefund cancellation = cancellation(orderId);
		if (cancellation.getStatus() != OrderRefund.Status.PROCESSING) {
			return;
		}

		if (!order.getPaymentId().equals(response.paymentId())
			|| cancellation.getPgRefundAmount().compareTo(response.pgRefundAmount()) != 0) {
			throw new BusinessException(OrderErrorCode.EXTERNAL_PAYMENT_ERROR);
		}

		if ("FAILED".equals(response.status())) {
			cancellation.failed();
		}
	}

	public void refundConfirmed(PaymentRefundCompletedEvent event) {
		if (event.eventId() == null) {
			throw new BusinessException(OrderErrorCode.ORDER_PAYMENT_EVENT_INVALID);
		}

		if (orderEventReceiptPort.isProcessed(event.eventId())) {
			return;
		}

		Order order = lock(event.orderId());
		OrderRefund cancellation = cancellation(event.orderId());
		if (!order.getPaymentId().equals(event.paymentId()) || !cancellation.getId().equals(event.cancellationId())
			|| event.refundId() == null || event.occurredAt() == null || event.pgRefundAmount() == null
			|| cancellation.getPgRefundAmount().compareTo(event.pgRefundAmount()) != 0) {
			throw new BusinessException(OrderErrorCode.ORDER_PAYMENT_EVENT_INVALID);
		}

		if (cancellation.getStatus() == OrderRefund.Status.COMPLETED) {
			return;
		}

		if (cancellation.getStatus() != OrderRefund.Status.PROCESSING || !order.canCancel()) {
			throw new BusinessException(OrderErrorCode.ORDER_CANCELLATION_STATE_CONFLICT);
		}

		cancellation.refunded(event.refundId(), event.occurredAt());
		orderEventPort.refundResources(order, cancellation);
		orderEventPort.refundCompleted(order, cancellation);
		orderEventReceiptPort.markProcessed(event.eventId());
	}

	@Transactional(readOnly = true)
	public OrderRefund cancellation(UUID orderId) {
		return orderRefundRepository.findByOrderId(orderId)
			.orElseThrow(() -> new BusinessException(OrderErrorCode.ORDER_CANCELLATION_NOT_FOUND));
	}

	private Order lock(UUID orderId) {
		return orderRepository.findByIdForUpdate(orderId)
			.orElseThrow(() -> new BusinessException(OrderErrorCode.ORDER_NOT_FOUND));
	}
}
