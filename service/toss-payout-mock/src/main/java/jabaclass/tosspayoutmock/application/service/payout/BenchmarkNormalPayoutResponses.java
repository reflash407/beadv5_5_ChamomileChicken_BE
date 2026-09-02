package jabaclass.tosspayoutmock.application.service.payout;

import java.util.function.Supplier;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import jabaclass.tosspayoutmock.infrastructure.config.MockTossPayoutProperties;
import lombok.RequiredArgsConstructor;

@Component
@Profile("payout-benchmark & !payout-benchmark-timeout")
@RequiredArgsConstructor
public class BenchmarkNormalPayoutResponses implements BenchmarkPayoutResponses {

	private final MockTossPayoutProperties properties;

	@Override
	public String respond(String key, String payload, boolean delayed, Supplier<String> newResponse)
		throws InterruptedException {
		Thread.sleep(properties.getNetworkDelayMs());
		return newResponse.get();
	}
}
