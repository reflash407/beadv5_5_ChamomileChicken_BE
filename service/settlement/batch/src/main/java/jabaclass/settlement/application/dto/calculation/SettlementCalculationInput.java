package jabaclass.settlement.application.dto.calculation;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import jabaclass.settlement.domain.model.settlement.SettlementTargetType;

/** JDBC 커서로 읽은 정산 타겟의 계산 입력. */
public record SettlementCalculationInput(
	UUID id,
	UUID sellerId,
	UUID orderId,
	UUID paymentId,
	UUID refundId,
	UUID orderCancellationId,
	UUID productId,
	SettlementTargetType type,
	String month,
	BigDecimal amount,
	LocalDateTime occurredAt,
	int quantity
) {

	private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");

	public YearMonth businessMonth() {
		return YearMonth.from(occurredAt.atOffset(ZoneOffset.UTC).atZoneSameInstant(BUSINESS_ZONE));
	}
}
