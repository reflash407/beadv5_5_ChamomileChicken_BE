package jabaclass.payout.contract;

import java.time.LocalDate;
import java.time.OffsetDateTime;

public record PayoutResponse(
	String id,
	String refPayoutId,
	String destination,
	String scheduleType,
	LocalDate payoutDate,
	PayoutAmount amount,
	String status,
	OffsetDateTime requestedAt,
	PayoutError error
) {
}
