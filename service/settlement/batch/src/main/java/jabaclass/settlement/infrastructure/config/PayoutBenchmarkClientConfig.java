package jabaclass.settlement.infrastructure.config;

import java.util.Set;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.web.client.RestTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.settlement.application.port.external.PayoutPort;
import jabaclass.settlement.infrastructure.client.payout.BenchmarkPayoutClient;
import jabaclass.settlement.infrastructure.client.payout.TossPayoutClient;

@Configuration
@Profile("dev & payout-benchmark-routing & !benchmark-job1")
public class PayoutBenchmarkClientConfig {

	@Bean
	@Primary
	public PayoutPort benchmarkPayoutClient(
		TossPayoutClient normal, @Qualifier("transferRestTemplate") RestTemplate http, ObjectMapper mapper,
		@Value("${settlement.benchmark.payout.delay-base-url}") String delayBaseUrl,
		@Value("${settlement.benchmark.payout.delay-keys}") Set<String> delayKeys,
		@Value("${clients.payout.api-key}") String apiKey,
		@Value("${clients.payout.security-key}") String securityKey
	) {
		TossPayoutClient delayed = new TossPayoutClient(http, mapper, delayBaseUrl, apiKey, securityKey);
		return new BenchmarkPayoutClient(normal, delayed, delayKeys);
	}
}
