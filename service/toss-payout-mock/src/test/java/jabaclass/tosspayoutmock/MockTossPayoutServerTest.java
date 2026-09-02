package jabaclass.tosspayoutmock;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;

import com.sun.net.httpserver.HttpServer;

import jabaclass.payout.contract.PayoutAmount;
import jabaclass.payout.contract.PayoutEncryption;
import jabaclass.payout.contract.PayoutEnvelope;
import jabaclass.payout.contract.PayoutPage;
import jabaclass.payout.contract.PayoutRequest;
import jabaclass.payout.contract.PayoutWebhook;
import jabaclass.payout.contract.PayoutWebhookSignature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
	"spring.datasource.url=jdbc:h2:mem:mock-toss-payout-test;DB_CLOSE_DELAY=-1",
	"mock-payout.scenario=FAIL_ONE", "mock-payout.network-delay-ms=0", "mock-payout.processing-delay-ms=200",
	"mock-payout.webhook-delay-ms=0", "mock-payout.webhook-interval-ms=100"
})
@ActiveProfiles("test")
class MockTossPayoutServerTest {

	private static final String SECURITY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
	private static final LinkedBlockingQueue<IncomingWebhook> WEBHOOKS = new LinkedBlockingQueue<>();
	private static HttpServer receiver;

	@DynamicPropertySource
	static void webhookTarget(DynamicPropertyRegistry registry) throws Exception {
		receiver = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
		receiver.createContext("/payout", exchange -> {
			WEBHOOKS.add(new IncomingWebhook(exchange.getRequestBody().readAllBytes(),
				exchange.getRequestHeaders().getFirst(PayoutWebhookSignature.TRANSMISSION_TIME),
				exchange.getRequestHeaders().getFirst(PayoutWebhookSignature.SIGNATURE)));
			exchange.sendResponseHeaders(200, -1);
			exchange.close();
		});
		receiver.start();
		registry.add("mock-payout.webhook-url", () -> "http://localhost:" + receiver.getAddress().getPort() + "/payout");
	}

	@AfterAll
	static void closeReceiver() {
		receiver.stop(0);
	}

	@LocalServerPort
	private int port;

	@Test
	void acknowledgesBothPayoutsAndSendsSeparateSignedFinalResults() throws Exception {
		JsonMapper json = JsonMapper.builder().build();
		PayoutEncryption encryption = new PayoutEncryption(SECURITY);
		PayoutRequest first = request();
		PayoutRequest second = request();
		RestClient client = RestClient.builder().baseUrl("http://localhost:" + port)
			.defaultHeaders(headers -> headers.setBasicAuth("mock_payout_key", "")).build();
		String encryptedResponse = client.post().uri("/v2/payouts").contentType(MediaType.TEXT_PLAIN)
			.header("Idempotency-Key", UUID.randomUUID().toString())
			.header(PayoutEncryption.SECURITY_HEADER, "ENCRYPTION")
			.body(encryption.encrypt(json.writeValueAsString(List.of(first, second))))
			.retrieve().body(String.class);
		PayoutEnvelope<PayoutPage> response = json.readValue(encryption.decrypt(encryptedResponse), new TypeReference<>() { });
		assertThat(response.entityBody().items()).allSatisfy(item -> assertThat(item.status()).isEqualTo("REQUESTED"));

		long timeout = Duration.ofSeconds(8).toMillis();
		PayoutWebhook firstResult = await(json, timeout);
		PayoutWebhook secondResult = await(json, timeout);
		assertThat(List.of(firstResult.entityBody().status(), secondResult.entityBody().status()))
			.containsExactlyInAnyOrder("FAILED", "COMPLETED");
		assertThat(List.of(firstResult.entityBody().refPayoutId(), secondResult.entityBody().refPayoutId()))
			.containsExactlyInAnyOrder(first.refPayoutId(), second.refPayoutId());
	}

	private PayoutWebhook await(JsonMapper json, long timeout) throws InterruptedException {
		IncomingWebhook delivery = WEBHOOKS.poll(timeout, TimeUnit.MILLISECONDS);
		assertThat(delivery).isNotNull();
		assertThat(PayoutWebhookSignature.verify(delivery.payload(), delivery.time(), delivery.signature(), SECURITY))
			.isTrue();
		return json.readValue(delivery.payload(), PayoutWebhook.class);
	}

	private PayoutRequest request() {
		return new PayoutRequest(UUID.randomUUID().toString(), "seller-" + UUID.randomUUID(), "EXPRESS", null,
			new PayoutAmount("KRW", new BigDecimal("10000")), "월정산");
	}

	private record IncomingWebhook(byte[] payload, String time, String signature) {
	}
}
