package jabaclass.payment.application.port.external;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** PG 조회 원문에서 검증에 필요한 거래 사실만 추출한다. */
public record GatewayPaymentResult(
	String orderId,
	String paymentKey,
	String status,
	BigDecimal totalAmount,
	LocalDateTime approvedAt,
	List<GatewayCancellationResult> cancellations) {
}
