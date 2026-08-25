package jabaclass.order.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderRefund;
import jabaclass.order.domain.model.OrderPriceSnapshot;

class OrderRefundMoneyTest {
	Order paid(String price, String deposit) {
		UUID orderId = UUID.randomUUID();
		UUID productId = UUID.randomUUID();
		UUID scheduleId = UUID.randomUUID();
		BigDecimal unitPrice = new BigDecimal(price);
		Order o =
			Order.pending(
				UUID.randomUUID(),
				productId,
				scheduleId,
				1,
				unitPrice,
				null,
				new BigDecimal(deposit),
				"TOSS",
				UUID.randomUUID().toString(),
				"request",
				java.time.Instant.now().plusSeconds(600)
			);
		org.springframework.test.util.ReflectionTestUtils.setField(o, "id", orderId);
		o.quote(
			new OrderPriceSnapshot(
				productId,
				UUID.randomUUID(),
				scheduleId,
				"수업",
				LocalDateTime.now().plusDays(10),
				1,
				unitPrice,
				unitPrice,
				BigDecimal.ZERO,
				BigDecimal.ZERO,
				unitPrice,
				unitPrice
			));
		o.pay(LocalDateTime.now());
		return o;
	}

	@Test
	void fullRefundReturnsFractionalDepositExactly() {
		OrderRefund c = OrderRefund.create(paid("1001.25", "0.25"), BigDecimal.ONE);
		assertThat(c.getPgRefundAmount()).isEqualByComparingTo("1001");
		assertThat(c.getDepositRefundAmount()).isEqualByComparingTo("0.25");
		assertThat(c.getTotalRefundAmount()).isEqualByComparingTo("1001.25");
		assertThat(c.getSellerGrossReversalAmount()).isEqualByComparingTo("1001.25");
	}

	@Test
	void depositOnlyRefundKeepsTwoDecimals() {
		OrderRefund c = OrderRefund.create(paid("10000.50", "10000.50"), new BigDecimal("0.8"));
		assertThat(c.getDepositRefundAmount()).isEqualByComparingTo("8000.40");
		assertThat(c.getPgRefundAmount()).isEqualByComparingTo("0");
	}

	@Test
	void pgRoundingNeverReturnsMoreDepositThanWasUsed() {
		OrderRefund c = OrderRefund.create(paid("1001.25", "0.25"), new BigDecimal("0.8"));
		assertThat(c.getDepositRefundAmount()).isEqualByComparingTo("0.25");
		assertThat(c.getTotalRefundAmount()).isEqualByComparingTo("800.25");
		assertThat(c.getTotalRefundAmount())
			.isEqualByComparingTo(c.getPgRefundAmount().add(c.getDepositRefundAmount()));
		assertThat(c.getSellerGrossReversalAmount())
			.isEqualByComparingTo(
				c.getTotalRefundAmount().add(c.getPlatformDiscountReversalAmount()));
	}

	@Test
	void roundedZeroReturnStillProducesCancellationRecord() {
		OrderRefund c = OrderRefund.create(paid("1", "0"), new BigDecimal("0.2"));
		assertThat(c.getTotalRefundAmount()).isEqualByComparingTo("0");
		assertThat(c.getStatus()).isEqualTo(OrderRefund.Status.PROCESSING);
		assertThat(c.getRefundRoundingAdjustmentAmount()).isEqualByComparingTo("0.20");
	}
}
