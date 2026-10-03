package jabaclass.settlement.infrastructure.client.payout;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import jabaclass.settlement.domain.model.payout.PayoutObservation;
import jabaclass.settlement.application.port.external.PayoutPort;

public record BenchmarkPayoutClient(PayoutPort normal, PayoutPort delayed, Set<String> delayedKeys)
	implements PayoutPort {

	public BenchmarkPayoutClient {
		delayedKeys = Set.copyOf(delayedKeys);
	}

	@Override
	public void requireConfigured() {
		normal.requireConfigured();
		delayed.requireConfigured();
	}

	@Override
	public String scope() {
		return normal.scope();
	}

	@Override
	public int requestLimit() {
		return normal.requestLimit();
	}

	@Override
	public Duration idempotencyWindow() {
		return normal.idempotencyWindow();
	}

	@Override
	public String encodeRequest(List<Instruction> instructions) {
		return normal.encodeRequest(instructions);
	}

	@Override
	public PayoutObservation decodeWebhook(String payload) {
		return normal.decodeWebhook(payload);
	}

	@Override
	public Submission submit(String payload, String idempotencyKey) {
		PayoutPort target = delayedKeys.contains(idempotencyKey) ? delayed : normal;
		return target.submit(payload, idempotencyKey);
	}

	@Override
	public PayoutObservation get(String payoutId) {
		return normal.get(payoutId);
	}

	@Override
	public Page list(LocalDate from, LocalDate to, String cursor, int limit) {
		return normal.list(from, to, cursor, limit);
	}
}
