package jabaclass.tosspayoutmock.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "mock-payout")
public class MockTossPayoutProperties {

	public enum Scenario { NORMAL, REJECT_BATCH, FAIL_ONE, SLOW_FIRST_RESPONSE, SLOW_ALL_RESPONSES, RATE_LIMIT_LIST }

	private String apiKey = "mock_payout_key";
	private String securityKey = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
	private String webhookUrl = "";
	private Scenario scenario = Scenario.NORMAL;
	private long networkDelayMs = 50;
	private long slowResponseMs = 8000;
	private long processingDelayMs = 1500;
	private long webhookDelayMs = 1000;
}
