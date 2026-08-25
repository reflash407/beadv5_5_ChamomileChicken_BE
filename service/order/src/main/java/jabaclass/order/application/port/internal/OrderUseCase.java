package jabaclass.order.application.port.internal;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import jabaclass.order.application.dto.PaymentCompletedEvent;
import jabaclass.order.application.dto.PaymentRefundCompletedEvent;
import jabaclass.order.domain.model.OrderStatus;
import jabaclass.order.presentation.dto.request.CreateOrderRequestDto;
import jabaclass.order.presentation.dto.request.OrderBulkReadRequestDto;
import jabaclass.order.presentation.dto.response.CreateOrderResponseDto;
import jabaclass.order.presentation.dto.response.OrderRefundInfoResponseDto;
import jabaclass.order.presentation.dto.response.OrderResponseDto;
import jabaclass.order.presentation.dto.response.OrderSettlementItemResponseDto;

public interface OrderUseCase {

	CreateOrderResponseDto create(UUID userId, CreateOrderRequestDto requestDto);

	OrderResponseDto getById(UUID userId, UUID orderId);

	OrderRefundInfoResponseDto getRefundInfo(UUID userId, UUID orderId);

	List<OrderResponseDto> getOrders(UUID userId, OrderStatus status);

	boolean validatePaymentAmount(
		UUID orderId,
		UUID paymentId,
		UUID userId,
		BigDecimal amount
	);

	void completePayment(PaymentCompletedEvent event);

	void completeRefund(PaymentRefundCompletedEvent event);

	void failPayment(UUID eventId, UUID orderId, UUID paymentId);

	void expireOrder(UUID eventId, UUID orderId, UUID paymentId);

	void refund(UUID userId, UUID orderId);

	List<OrderSettlementItemResponseDto> getOrdersByIds(OrderBulkReadRequestDto requestDto);
}
