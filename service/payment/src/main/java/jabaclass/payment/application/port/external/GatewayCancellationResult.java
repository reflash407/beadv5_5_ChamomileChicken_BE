package jabaclass.payment.application.port.external;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record GatewayCancellationResult(
	String transactionKey, String reason, String status, BigDecimal amount, LocalDateTime canceledAt
) {
}
