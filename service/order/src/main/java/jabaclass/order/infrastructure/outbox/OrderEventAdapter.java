package jabaclass.order.infrastructure.outbox;

import java.math.BigDecimal;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.order.application.port.external.OrderEventPort;
import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderRefund;
import jabaclass.order.infrastructure.kafka.ai.dto.OrderCompletedEvent;
import jabaclass.order.infrastructure.kafka.product.dto.StockReservationEvent;
import jabaclass.order.infrastructure.kafka.settlement.dto.SettlementPaymentCompletedEvent;
import jabaclass.order.infrastructure.kafka.settlement.dto.SettlementRefundCompletedEvent;
import jabaclass.order.infrastructure.kafka.user.dto.DepositHoldEvent;
import lombok.RequiredArgsConstructor;

/** 전송 DTO 생성·JSON 직렬화·Outbox 저장을 담당하며 호출자의 트랜잭션에 참여한다. */
@Component
@RequiredArgsConstructor
public class OrderEventAdapter implements OrderEventPort {

	private final OutboxRepository outboxRepository;
	private final ObjectMapper objectMapper;

	@Override
	public void paymentCompleted(Order order) {
		publish(order, EventType.SETTLEMENT_PAYMENT_COMPLETED, new SettlementPaymentCompletedEvent(
			UUID.randomUUID(),
			order.getId(),
			order.getPaymentId(),
			order.getSellerId(),
			order.getProductId(),
			order.getSellerGrossAmount(),
			order.getPaidAt(),
			"SALE:" + order.getId(),
			order.getOriginalAmount(),
			order.getSellerDiscountAmount(),
			order.getPlatformDiscountAmount(),
			order.getQuantity()
		));
	}

	@Override
	public void orderCompleted(Order order) {
		publish(order, EventType.ORDER_COMPLETED, new OrderCompletedEvent(
			UUID.randomUUID(),
			order.getId(),
			order.getUserId(),
			order.getProductId()
		));
	}

	@Override
	public void confirmResources(Order order) {
		stockEvent(order, EventType.ORDER_STOCK_CONFIRM_REQUESTED, null);
		if (order.getDepositAmount().signum() > 0) {
			depositEvent(
				order,
				EventType.ORDER_DEPOSIT_CAPTURE_REQUESTED,
				order.getDepositAmount(),
				null
			);
		}
	}

	@Override
	public void releaseResources(Order order) {
		stockEvent(order, EventType.ORDER_STOCK_RELEASE_REQUESTED, null);
		if (order.getRequestedDepositAmount().signum() > 0) {
			depositEvent(
				order,
				EventType.ORDER_DEPOSIT_RELEASE_REQUESTED,
				order.getRequestedDepositAmount(),
				null
			);
		}
	}

	@Override
	public void refundCompleted(Order order, OrderRefund cancellation) {
		publish(order, EventType.SETTLEMENT_REFUND_COMPLETED, new SettlementRefundCompletedEvent(
			UUID.randomUUID(),
			order.getId(),
			order.getPaymentId(),
			cancellation.getRefundId(),
			order.getSellerId(),
			order.getProductId(),
			cancellation.getSellerGrossReversalAmount(),
			cancellation.getRefundedAt(),
			cancellation.getId(),
			"REFUND:" + cancellation.getId(),
			order.getQuantity()
		));
	}

	@Override
	public void refundResources(Order order, OrderRefund cancellation) {
		stockEvent(order, EventType.ORDER_STOCK_REFUND_REQUESTED, cancellation.getId());
		if (cancellation.getDepositRefundAmount().signum() > 0) {
			depositEvent(
				order,
				EventType.ORDER_DEPOSIT_RETURN_REQUESTED,
				cancellation.getDepositRefundAmount(),
				cancellation.getId()
			);
		}
	}

	private void stockEvent(Order order, EventType type, UUID cancellationId) {
		publish(order, type, new StockReservationEvent(
			UUID.randomUUID(),
			order.getId(),
			order.getUserId(),
			order.getProductScheduleId(),
			order.getQuantity(),
			order.getPaymentDeadline(),
			cancellationId
		));
	}

	private void depositEvent(
		Order order,
		EventType type,
		BigDecimal amount,
		UUID cancellationId
	) {
		publish(order, type, new DepositHoldEvent(
			UUID.randomUUID(),
			order.getId(),
			order.getUserId(),
			amount,
			order.getPaymentDeadline(),
			cancellationId
		));
	}

	private void publish(Order order, EventType type, Object payload) {
		try {
			outboxRepository.save(
				OutboxEvent.create(
					"ORDER",
					order.getId().toString(),
					type,
					objectMapper.writeValueAsString(payload)
				));
		} catch (JsonProcessingException exception) {
			throw new IllegalStateException("Outbox 직렬화 실패", exception);
		}
	}
}
