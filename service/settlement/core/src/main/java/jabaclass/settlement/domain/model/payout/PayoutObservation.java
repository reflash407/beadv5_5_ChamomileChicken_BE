package jabaclass.settlement.domain.model.payout;

import java.math.BigDecimal;
import java.time.LocalDate;

public record PayoutObservation(
	String id, String refPayoutId, String destination, LocalDate payoutDate, String currency, BigDecimal amount,
	PayoutItem.Status status, String providerStatus, String errorCode
) {
	public boolean hasRequiredEvidence() {
		return id != null && !id.isBlank() && id.length() <= 35
			&& destination != null && !destination.isBlank() && currency != null && !currency.isBlank() && amount != null
			&& status != null && status != PayoutItem.Status.AWAITING_ACCEPTANCE && status != PayoutItem.Status.NOT_ACCEPTED;
	}
}
