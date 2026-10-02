package jabaclass.settlement.domain.model.payout;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jabaclass.settlement.domain.model.payout.PayoutItem.Status;
import lombok.Getter;

@Entity
@Getter
@Table(name = "payout_status_history", indexes = @Index(
	name = "idx_payout_status_history_item", columnList = "payout_item_id, id"))
public class PayoutStatusChange {

	public enum Source {
		PREPARED, RETRY_PREPARED, SEND_LIMIT, POST_RESPONSE, WEBHOOK, WEBHOOK_LOOKUP, PROVIDER_LOOKUP, RECOVERY_LIST
	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, updatable = false)
	private UUID payoutItemId;

	@Enumerated(EnumType.STRING)
	@Column(length = 24, updatable = false)
	private Status previousStatus;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 24, updatable = false)
	private Status nextStatus;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 24, updatable = false)
	private Source source;

	@Column(length = 255, updatable = false)
	private String evidence;

	@Column(length = 64, updatable = false)
	private String eventId;

	@Column(nullable = false, updatable = false)
	private Instant changedAt;

	protected PayoutStatusChange() {
	}

	public PayoutStatusChange(UUID payoutItemId, Status previousStatus, Status nextStatus,
		Source source, String evidence, String eventId, Instant changedAt
	) {
		this.payoutItemId = payoutItemId;
		this.previousStatus = previousStatus;
		this.nextStatus = nextStatus;
		this.source = source;
		this.evidence = evidence;
		this.eventId = eventId;
		this.changedAt = changedAt;
	}
}
