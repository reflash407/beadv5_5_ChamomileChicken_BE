package jabaclass.settlement.domain.model.payout;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = lombok.AccessLevel.PROTECTED)
@Table(name = "payout_webhook_inbox", indexes =
	@Index(name = "idx_payout_inbox_pending", columnList = "processed_at,next_retry_at"))
public class PayoutWebhookInbox {

	@Id
	@Column(length = 64)
	private String eventId;

	@Column(nullable = false, columnDefinition = "text")
	private String payload;

	@Column(nullable = false)
	private Instant receivedAt;

	private Instant processedAt;
	private Instant nextRetryAt;
	private int attemptCount;
	private String lastErrorCode;

	public PayoutWebhookInbox(String eventId, String payload, Instant now) {
		this.eventId = eventId;
		this.payload = payload;
		receivedAt = now;
		nextRetryAt = now;
	}

	public void reserveUntil(Instant until) {
		nextRetryAt = until;
	}

	public void processed(Instant now) {
		processedAt = now;
		lastErrorCode = null;
	}

	public void retainForReview(Instant now) {
		processedAt = now;
		lastErrorCode = "PAYOUT_MANUAL_REVIEW";
	}

	public void defer(String code, Instant next) {
		attemptCount++;
		lastErrorCode = code;
		nextRetryAt = next;
	}
}
