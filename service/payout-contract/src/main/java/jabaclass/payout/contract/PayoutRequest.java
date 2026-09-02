package jabaclass.payout.contract;

import java.time.LocalDate;

public record PayoutRequest(
	String refPayoutId,
	String destination,
	String scheduleType,
	LocalDate payoutDate,
	PayoutAmount amount,
	String transactionDescription
) {
}
