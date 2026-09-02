package jabaclass.tosspayoutmock.domain.model.payout;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

import jabaclass.payout.contract.PayoutAmount;
import jabaclass.payout.contract.PayoutError;
import jabaclass.payout.contract.PayoutRequest;
import jabaclass.payout.contract.PayoutResponse;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = lombok.AccessLevel.PROTECTED)
@Table(name = "mock_toss_payouts", indexes = @Index(name = "idx_mock_toss_payout_date", columnList = "payout_date"))
public class MockPayout {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long sequence;

	@Column(nullable = false, unique = true, length = 35)
	private String providerId;

	@Column(nullable = false, unique = true, length = 50)
	private String refPayoutId;

	@Column(nullable = false)
	private String destination;

	@Column(nullable = false)
	private String scheduleType;

	@Column(nullable = false)
	private LocalDate payoutDate;

	@Column(nullable = false, precision = 19, scale = 2)
	private BigDecimal amount;

	@Column(nullable = false)
	private Instant requestedAt;

	@Column(nullable = false)
	private String status;

	private Instant nextTransitionAt;
	private Instant nextWebhookAt;
	private Instant webhookSentAt;
	private Instant terminalAt;
	private boolean failPayment;

	public MockPayout(PayoutRequest request, LocalDate date, boolean fail, Instant now, Instant next) {
		providerId = "po_" + UUID.randomUUID().toString().replace("-", "");
		refPayoutId = request.refPayoutId();
		destination = request.destination();
		scheduleType = request.scheduleType();
		payoutDate = date;
		amount = request.amount().value();
		failPayment = fail;
		requestedAt = now;
		nextTransitionAt = next;
		status = "REQUESTED";
	}

	public void advance(Instant now, long processingDelayMillis, long webhookDelayMillis) {
		if ("REQUESTED".equals(status)) {
			status = "IN_PROGRESS";
			nextTransitionAt = now.plusMillis(processingDelayMillis);
		} else {
			status = failPayment ? "FAILED" : "COMPLETED";
			nextTransitionAt = null;
			terminalAt = now;
			nextWebhookAt = now.plusMillis(webhookDelayMillis);
		}
	}

	public void markWebhookSent(Instant now) {
		webhookSentAt = now;
		nextWebhookAt = null;
	}

	public void reserveWebhook(Instant next) {
		nextWebhookAt = next;
	}

	public PayoutResponse response() {
		PayoutError error = "FAILED".equals(status) ? new PayoutError("MOCK_BANK_ERROR", "Mock payout rejected by bank") : null;
		return new PayoutResponse(providerId, refPayoutId, destination, scheduleType, payoutDate,
			new PayoutAmount("KRW", amount), status, requestedAt.atOffset(ZoneOffset.UTC), error);
	}
}
