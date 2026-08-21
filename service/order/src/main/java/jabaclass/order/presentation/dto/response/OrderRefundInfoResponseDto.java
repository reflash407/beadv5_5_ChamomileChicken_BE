package jabaclass.order.presentation.dto.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderRefund;

public record OrderRefundInfoResponseDto(
	UUID orderId,
	LocalDate classStartDate,
	LocalDateTime refundProcessedAt,
	BigDecimal refundRate,
	BigDecimal paymentRefundAmount,
	BigDecimal depositRefundAmount,
	BigDecimal totalRefundAmount,
	UUID cancellationId,
	String status,
	BigDecimal sellerGrossReversalAmount) {
	public static OrderRefundInfoResponseDto of(LocalDate start, Order o, OrderRefund c) {
		return new OrderRefundInfoResponseDto(
			o.getId(),
			start,
			c.getRefundedAt(),
			c.getRefundRate(),
			c.getPgRefundAmount(),
			c.getDepositRefundAmount(),
			c.getTotalRefundAmount(),
			c.getId(),
			c.getStatus().name(),
			c.getSellerGrossReversalAmount()
		);
	}
}
