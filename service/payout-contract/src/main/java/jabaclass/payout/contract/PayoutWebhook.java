package jabaclass.payout.contract;

import java.time.OffsetDateTime;

public record PayoutWebhook(
	String eventType,
	String eventId,
	OffsetDateTime createdAt,
	String version,
	String entityType,
	PayoutResponse entityBody
) {
}
