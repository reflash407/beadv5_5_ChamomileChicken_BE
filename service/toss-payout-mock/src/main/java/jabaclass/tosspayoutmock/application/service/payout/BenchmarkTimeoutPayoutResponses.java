package jabaclass.tosspayoutmock.application.service.payout;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import jabaclass.tosspayoutmock.infrastructure.config.MockTossPayoutProperties;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@Profile("payout-benchmark & payout-benchmark-timeout")
public class BenchmarkTimeoutPayoutResponses implements BenchmarkPayoutResponses {

	private final MockTossPayoutProperties properties;
	private final long firstDelayMs;
	private final ConcurrentMap<String, Receipt> ledger = new ConcurrentHashMap<>();

	public BenchmarkTimeoutPayoutResponses(
		MockTossPayoutProperties properties,
		@Value("${mock-payout.benchmark-first-delay-ms}") long firstDelayMs
	) {
		this.properties = properties;
		this.firstDelayMs = firstDelayMs;
	}

	@Override
	public String respond(String key, String payload, boolean delayed, Supplier<String> newResponse)
		throws InterruptedException {
		Receipt receipt = new Receipt(payload, newResponse.get());
		Receipt previous = ledger.putIfAbsent(key, receipt);
		if (previous != null) {
			if (!previous.payload().equals(payload)) {
				throw new ResponseStatusException(HttpStatus.CONFLICT, "Idempotency key payload mismatch");
			}
			log.info("[BENCHMARK_PAYOUT_LEDGER] key={} event=REPLAYED delayed={}", key, delayed);
			Thread.sleep(properties.getNetworkDelayMs());
			return previous.response();
		}

		log.info("[BENCHMARK_PAYOUT_LEDGER] key={} event=ACCEPTED delayed={}", key, delayed);
		Thread.sleep(delayed ? firstDelayMs : properties.getNetworkDelayMs());
		return receipt.response();
	}

	private record Receipt(String payload, String response) {}
}
