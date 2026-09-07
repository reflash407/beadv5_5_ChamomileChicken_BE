package jabaclass.settlement.application.port.external;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import jabaclass.settlement.domain.model.payout.PayoutObservation;

public interface PayoutPort {

	void requireConfigured();

	String scope();

	int requestLimit();

	Duration idempotencyWindow();

	String encodeRequest(List<Instruction> instructions);

	PayoutObservation decodeWebhook(String payload);

	Submission submit(String payload, String idempotencyKey);

	PayoutObservation get(String payoutId);

	Page list(LocalDate from, LocalDate to, String cursor, int limit);


	record Instruction(UUID reference, String destination, BigDecimal amount, String currency, String description) {
	}

	record Page(boolean hasMore, int size, String nextCursor, List<PayoutObservation> items) {
	}

	record Submission(
		Outcome outcome, List<PayoutObservation> items, String code, Duration retryAfter,
		boolean immediateRetry, boolean transportFailure
	) {

		public Submission(Outcome outcome, List<PayoutObservation> items, String code, Duration retryAfter, boolean immediateRetry) {
			this(outcome, items, code, retryAfter, immediateRetry, false);
		}

		public enum Outcome { ACCEPTED, REJECTED, RATE_LIMITED, UNCERTAIN }

		public static Submission rateLimited(Duration retryAfter) {
			return new Submission(Outcome.RATE_LIMITED, List.of(), "HTTP_429", retryAfter, false);
		}

		public static Submission transportFailure(String code, Duration retryAfter, boolean immediateRetry) {
			return new Submission(Outcome.UNCERTAIN, List.of(), code, retryAfter, immediateRetry, true);
		}

		public static Submission uncertain(String code, Duration retryAfter, boolean immediateRetry) {
			return new Submission(Outcome.UNCERTAIN, List.of(), code, retryAfter, immediateRetry);
		}
	}

}
