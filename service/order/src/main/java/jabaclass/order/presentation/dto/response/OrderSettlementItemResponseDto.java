package jabaclass.order.presentation.dto.response;

import java.math.BigDecimal;
import java.util.UUID;

import jabaclass.order.domain.model.Order;

public record OrderSettlementItemResponseDto(
	UUID orderId,
	UUID productScheduleId,
	UUID sellerId,
	UUID buyerId,
	Integer quantity,
	BigDecimal unitPrice,
	BigDecimal orderPrice,
	String orderStatus) {
	public static OrderSettlementItemResponseDto from(Order order) {
		return new OrderSettlementItemResponseDto(
			order.getId(),
			order.getProductScheduleId(),
			order.getSellerId(),
			order.getUserId(),
			order.getQuantity(),
			order.getUnitPrice(),
			order.getTotalAmount(),
			order.getStatus().name()
		);
	}
}
