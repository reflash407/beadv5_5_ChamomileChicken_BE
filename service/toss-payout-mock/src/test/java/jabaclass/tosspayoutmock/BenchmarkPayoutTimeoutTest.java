package jabaclass.tosspayoutmock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import jabaclass.payout.contract.PayoutAmount;
import jabaclass.payout.contract.PayoutEncryption;
import jabaclass.payout.contract.PayoutEnvelope;
import jabaclass.payout.contract.PayoutPage;
import jabaclass.payout.contract.PayoutRequest;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
	"mock-payout.benchmark-first-delay-ms=3000",
	"mock-payout.network-delay-ms=0"
})
@ActiveProfiles({"payout-benchmark", "payout-benchmark-timeout"})
class BenchmarkPayoutTimeoutTest {

	private static final String PATH = "/benchmark/timeout/v2/payouts";
	private static final String SECURITY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

	@LocalServerPort
	private int port;

	@Test
	void timesOutTheFirstResponseAndReplaysOnlyOnTheBenchmarkEndpoint() throws Exception {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setReadTimeout(Duration.ofMillis(1200));
		RestClient client = RestClient.builder()
			.baseUrl("http://localhost:" + port)
			.requestFactory(factory)
			.defaultHeaders(headers -> headers.setBasicAuth("mock_payout_key", ""))
			.build();
		JsonMapper json = JsonMapper.builder().build();
		PayoutEncryption encryption = new PayoutEncryption(SECURITY);
		PayoutRequest request = new PayoutRequest(UUID.randomUUID().toString(), "seller-1", "EXPRESS", null,
			new PayoutAmount("KRW", new BigDecimal("10000")), "월정산");
		String payload = encryption.encrypt(json.writeValueAsString(List.of(request)));
		PayoutRequest normal = new PayoutRequest(UUID.randomUUID().toString(), "seller-2", "EXPRESS", null,
			request.amount(), "월정산");
		String normalPayload = encryption.encrypt(json.writeValueAsString(List.of(normal)));

		assertThat(post(client, "/v2/payouts", "normal-key", normalPayload)).isNotBlank();
		assertThatThrownBy(() -> post(client, PATH, "slow-key", payload))
			.isInstanceOf(RestClientException.class)
			.hasRootCauseInstanceOf(SocketTimeoutException.class);
		String replay = encryption.decrypt(post(client, PATH, "slow-key", payload));
		PayoutEnvelope<PayoutPage> response = json.readValue(replay, new TypeReference<>() {});
		assertThat(response.entityBody().items()).singleElement()
			.satisfies(item -> assertThat(item.refPayoutId()).isEqualTo(request.refPayoutId()));
		assertThatThrownBy(() -> post(client, PATH, "slow-key", encryption.encrypt("[" + json.writeValueAsString(request) + ","
			+ json.writeValueAsString(request) + "]"))).isInstanceOf(HttpClientErrorException.Conflict.class);
	}

	private String post(RestClient client, String path, String key, String payload) {
		return client.post().uri(path).contentType(MediaType.TEXT_PLAIN)
			.header("Idempotency-Key", key)
			.header(PayoutEncryption.SECURITY_HEADER, "ENCRYPTION")
			.body(payload)
			.retrieve().body(String.class);
	}
}
