package jabaclass.settlement.domain.model.payout;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.NoArgsConstructor;

@Entity
@NoArgsConstructor(access = lombok.AccessLevel.PROTECTED)
@Table(name = "payout_reconciliation_findings")
public class PayoutFinding {

	@Id
	@Column(length = 64)
	private String id;

	@Column(nullable = false)
	private String kind;

	private String refPayoutId;
	@Column(name = "toss_payout_id")
	private String providerPayoutId;
	private LocalDate payoutDateFrom;
	private LocalDate payoutDateTo;
	private Instant resolvedAt;

	@Column(nullable = false)
	private Instant detectedAt;

	public PayoutFinding(
		String id, String kind, String ref, String providerId, LocalDate from, LocalDate to, Instant now
	) {
		this.id = id;
		this.kind = kind;
		refPayoutId = ref;
		providerPayoutId = providerId;
		payoutDateFrom = from;
		payoutDateTo = to;
		detectedAt = now;
	}

	public static String keyFor(String kind, String reference, String providerId, LocalDate from, LocalDate to) {
		return UUID.nameUUIDFromBytes(String.join("|", kind, String.valueOf(reference),
			String.valueOf(providerId), String.valueOf(from), String.valueOf(to))
			.getBytes(StandardCharsets.UTF_8)).toString();
	}

	public void detectAgain(Instant now) {
		detectedAt = now;
		resolvedAt = null;
	}
}
