package jabaclass.settlement.application.service.payout;

import java.time.Duration;

import org.springframework.stereotype.Component;

import jabaclass.settlement.application.port.external.TransferRetryDelayPort;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class PayoutRequestPacer {

	private final PayoutPolicy policy;
	private final TransferRetryDelayPort delay;
	private long lastRequestAt = System.nanoTime();

	public synchronized long awaitSlot() {
		long acquired = System.nanoTime();
		long remaining = policy.requestInterval().toNanos() - (acquired - lastRequestAt);
		if (remaining > 0) {
			delay.pause(Duration.ofNanos(remaining));
		}
		lastRequestAt = System.nanoTime();
		return acquired;
	}
}
