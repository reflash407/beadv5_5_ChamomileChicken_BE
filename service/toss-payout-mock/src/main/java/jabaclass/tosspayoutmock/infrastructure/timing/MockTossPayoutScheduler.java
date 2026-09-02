package jabaclass.tosspayoutmock.infrastructure.timing;

import java.time.OffsetDateTime;

import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import jabaclass.payout.contract.PayoutWebhookSignature;
import jabaclass.tosspayoutmock.application.service.payout.MockTossPayoutProgressService;
import jabaclass.tosspayoutmock.application.service.payout.MockTossPayoutProgressService.Delivery;
import jabaclass.tosspayoutmock.infrastructure.config.MockTossPayoutProperties;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

@Slf4j
@Component
@Profile("!payout-benchmark")
public class MockTossPayoutScheduler {

	private final MockTossPayoutProgressService progress;
	private final MockTossPayoutProperties properties;
	private final ObjectMapper json;
	private final RestClient http;

	public MockTossPayoutScheduler(
		MockTossPayoutProgressService progress, MockTossPayoutProperties properties, ObjectMapper json
	) {
		this.progress = progress;
		this.properties = properties;
		this.json = json;
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(1000);
		factory.setReadTimeout(2000);
		http = RestClient.builder().requestFactory(factory).build();
	}

	@Scheduled(fixedDelayString = "${mock-payout.progress-interval-ms:200}")
	public void advance() {
		progress.progress();
	}

	@Scheduled(fixedDelayString = "${mock-payout.webhook-interval-ms:500}")
	public void notifyMerchant() {
		if (properties.getWebhookUrl().isBlank()) {
			return;
		}
		for (Delivery delivery : progress.reserveWebhooks()) {
			byte[] payload = json.writeValueAsBytes(delivery.webhook());
			String time = OffsetDateTime.now().toString();
			String signature = PayoutWebhookSignature.sign(payload, time, properties.getSecurityKey());
			try {
				http.post().uri(properties.getWebhookUrl()).contentType(MediaType.APPLICATION_JSON)
					.header(PayoutWebhookSignature.TRANSMISSION_TIME, time)
					.header(PayoutWebhookSignature.SIGNATURE, signature)
					.body(payload).retrieve().toBodilessEntity();
				progress.delivered(delivery.sequence());
			} catch (RestClientException e) {
				log.warn("Mock payout webhook will be retried. eventId={}", delivery.webhook().eventId());
			}
		}
	}
}
