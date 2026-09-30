package jabaclass.order.presentation.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderStatus;

public record CreateOrderResponseDto(
	UUID id,
	UUID buyerId,
	UUID sellerId,
	UUID productId,
	UUID productScheduleId,
	Integer quantity,
	BigDecimal unitPrice,
	BigDecimal totalAmount,
	BigDecimal depositAmount,
	BigDecimal pgAmount,
	UUID paymentId,
	String paymentStatus,
	boolean requiresPgPayment,
	OrderStatus status,
	String nextAction,
	Instant paymentDeadline,
	String checkoutRejectionCode) {
	public static CreateOrderResponseDto of(Order order) {
		return new CreateOrderResponseDto(
			order.getId(),
			order.getUserId(),
			order.getSellerId(),
			order.getProductId(),
			order.getProductScheduleId(),
			order.getQuantity(),
			order.getUnitPrice(),
			order.getTotalAmount(),
			order.getDepositAmount(),
			order.getPgAmount(),
			order.getPaymentId(),
			order.getPaymentStatusSnapshot(),
			order.requiresPgPayment(),
			order.getStatus(),
			nextAction(order),
			order.getPaymentDeadline(),
			order.getCheckoutRejectionCode()
		);
	}

	private static String nextAction(Order order) {
		if (order.getStatus() == OrderStatus.PAID) {
			return "COMPLETED";
		}
		if (!order.isPending()) {
			return "FINISHED";
		}
		return order.requiresPgPayment() ? "PG_REQUIRED" : "WAIT_FOR_ORDER";
	}
}
