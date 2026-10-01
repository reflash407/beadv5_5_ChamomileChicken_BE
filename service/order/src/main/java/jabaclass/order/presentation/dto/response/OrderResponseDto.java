package jabaclass.order.presentation.dto.response;

import java.math.BigDecimal;
import java.util.UUID;

import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderStatus;

public record OrderResponseDto(
	UUID id,
	UUID productId,
	UUID productScheduleId,
	UUID sellerId,
	UUID buyerId,
	Integer quantity,
	BigDecimal unitPrice,
	BigDecimal totalAmount,
	BigDecimal depositAmount,
	BigDecimal pgAmount,
	UUID paymentId,
	OrderStatus status,
	BigDecimal originalAmount,
	BigDecimal sellerDiscountAmount,
	BigDecimal platformDiscountAmount,
	BigDecimal sellerGrossAmount,
	java.time.Instant paymentDeadline,
	String paymentStatus,
	String checkoutRejectionCode) {
	public static OrderResponseDto from(Order order) {
		return new OrderResponseDto(
			order.getId(),
			order.getProductId(),
			order.getProductScheduleId(),
			order.getSellerId(),
			order.getUserId(),
			order.getQuantity(),
			order.getUnitPrice(),
			order.getTotalAmount(),
			order.getDepositAmount(),
			order.getPgAmount(),
			order.getPaymentId(),
			order.getStatus(),
			order.getOriginalAmount(),
			order.getSellerDiscountAmount(),
			order.getPlatformDiscountAmount(),
			order.getSellerGrossAmount(),
			order.getPaymentDeadline(),
			order.getPaymentStatusSnapshot(),
			order.getCheckoutRejectionCode()
		);
	}
}
