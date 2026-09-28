package jabaclass.settlement.infrastructure.client.payout;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.nimbusds.jose.JOSEException;

import jabaclass.payout.contract.PayoutAmount;
import jabaclass.payout.contract.PayoutEncryption;
import jabaclass.payout.contract.PayoutEnvelope;
import jabaclass.payout.contract.PayoutError;
import jabaclass.payout.contract.PayoutPage;
import jabaclass.payout.contract.PayoutResponse;
import jabaclass.payout.contract.PayoutRequest;
import jabaclass.payout.contract.PayoutWebhook;
import jabaclass.settlement.application.exception.PayoutLookupException;
import jabaclass.settlement.application.port.external.PayoutPort;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.PayoutErrorCode;
import jabaclass.settlement.domain.model.payout.PayoutObservation;
import jabaclass.settlement.domain.model.payout.PayoutItem.Status;

@Component
public class TossPayoutClient implements PayoutPort {

	private static final TypeReference<PayoutEnvelope<PayoutPage>> LIST = new TypeReference<>() { };
	private static final TypeReference<PayoutEnvelope<PayoutResponse>> SINGLE = new TypeReference<>() { };
	private static final Set<String> REJECTED = Set.of(
		"INVALID_REQUEST", "INVALID_ENCRYPTION", "INVALID_PAYOUT_DATE", "EXCEEDED_PAYOUT_DATE",
		"EXCEEDED_PAYOUT_BALANCE_AMOUNT", "INVALID_SELLER_INFO", "INVALID_PAYOUT_REQUEST",
		"INCORRECT_PAYOUT_DATE_FORMAT", "EXCEED_MAXIMUM_REQUESTS", "UNAUTHORIZED_KEY",
		"FORBIDDEN_REQUEST", "FORBIDDEN_SELLER_PAYOUT", "FORBIDDEN_OVERDUE_PAYOUT_FEE",
		"FORBIDDEN_ACCOUNT_SUSPENDED", "NOT_FOUND_SELLER"
	);
	private static final Set<String> LOOKUP_FIRST = Set.of("DUPLICATE_PAYOUT_REQUEST", "IDEMPOTENCY_KEY_CONFLICT");

	private final RestTemplate http;
	private final ObjectMapper json;
	private final ObjectWriter requestWriter;
	private final String endpoint;
	private final String apiKey;
	private final String securityKey;
	private final String scope;

	public TossPayoutClient(
		@Qualifier("transferRestTemplate") RestTemplate http,
		ObjectMapper mapper,
		@Value("${clients.payout.base-url:http://localhost:9006}") String url,
		@Value("${clients.payout.api-key:}") String apiKey,
		@Value("${clients.payout.security-key:}") String securityKey
	) {
		this.http = http;
		json = mapper.copy().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
		requestWriter = mapper.copy().setDefaultPropertyInclusion(JsonInclude.Include.NON_NULL).writer();
		endpoint = url.replaceFirst("/+$", "") + "/v2/payouts";
		this.apiKey = apiKey;
		this.securityKey = securityKey;
		scope = UUID.nameUUIDFromBytes((endpoint + "\n" + apiKey).getBytes(StandardCharsets.UTF_8)).toString();
	}

	@Override
	public void requireConfigured() {
		if (apiKey.isBlank() || !securityKey.matches("[0-9a-fA-F]{64}")) {
			throw new BusinessException(PayoutErrorCode.PAYOUT_CONFIGURATION_INVALID,
				"TOSS_PAYOUT_API_KEY와 TOSS_PAYOUT_SECURITY_KEY를 설정해야 합니다.");
		}
	}

	@Override
	public String scope() {
		return scope;
	}

	@Override
	public int requestLimit() {
		return 100;
	}

	@Override
	public Duration idempotencyWindow() {
		return Duration.ofDays(15);
	}

	@Override
	public String encodeRequest(List<Instruction> instructions) {
		List<PayoutRequest> requests = instructions.stream().map(item ->
			new PayoutRequest(item.reference().toString(), item.destination(), "EXPRESS", null,
				new PayoutAmount(item.currency(), item.amount()), item.description())).toList();
		try {
			return requestWriter.writeValueAsString(requests);
		} catch (JsonProcessingException e) {
			throw new BusinessException(PayoutErrorCode.PAYOUT_REQUEST_ENCODING_FAILED, e);
		}
	}

	@Override
	public PayoutObservation decodeWebhook(String payload) {
		try {
			PayoutWebhook webhook = json.readValue(payload, PayoutWebhook.class);
			if (webhook == null || webhook.entityBody() == null) {
				throw new BusinessException(PayoutErrorCode.PAYOUT_WEBHOOK_INVALID);
			}
			return toObservation(webhook.entityBody(), false);
		} catch (JsonProcessingException e) {
			throw new BusinessException(PayoutErrorCode.PAYOUT_WEBHOOK_INVALID, e);
		}
	}

	@Override
	public Submission submit(String payload, String idempotencyKey) {
		try {
			PayoutEncryption encryption = new PayoutEncryption(securityKey);
			HttpHeaders headers = headers();
			headers.setContentType(MediaType.TEXT_PLAIN);
			headers.set(PayoutEncryption.SECURITY_HEADER, "ENCRYPTION");
			headers.set("Idempotency-Key", idempotencyKey);
			String response = http.postForObject(endpoint, new HttpEntity<>(encryption.encrypt(payload), headers), String.class);
			PayoutEnvelope<PayoutPage> envelope = json.readValue(encryption.decrypt(response), LIST);
			PayoutPage page = envelope == null ? null : envelope.entityBody();
			if (page == null || page.items() == null || page.hasMore()
				|| page.size() != page.items().size() || page.items().stream().anyMatch(Objects::isNull)) {
				return Submission.uncertain("INVALID_ACCEPTANCE_RESPONSE", Duration.ZERO, false);
			}
			return new Submission(Submission.Outcome.ACCEPTED, page.items().stream().map(item -> toObservation(item, true)).toList(), null, Duration.ZERO, false);
		} catch (RestClientResponseException e) {
			return classify(e);
		} catch (ResourceAccessException e) {
			return Submission.transportFailure("PAYOUT_RESPONSE_UNCERTAIN", Duration.ZERO, true);
		} catch (RestClientException | JOSEException | ParseException | JsonProcessingException | IllegalArgumentException e) {
			return Submission.uncertain("PAYOUT_RESPONSE_UNCERTAIN", Duration.ZERO, true);
		}
	}

	@Override
	public PayoutObservation get(String payoutId) {
		URI uri = UriComponentsBuilder.fromUriString(endpoint).pathSegment("{id}").encode().buildAndExpand(payoutId).toUri();
		return toObservation(read(uri, SINGLE), false);
	}

	@Override
	public Page list(LocalDate from, LocalDate to, String cursor, int limit) {
		UriComponentsBuilder uri = UriComponentsBuilder.fromUriString(endpoint)
			.queryParam("payoutDateGte", from)
			.queryParam("payoutDateLte", to)
			.queryParam("limit", limit);
		if (cursor != null) {
			uri.queryParam("startingAfter", "{cursor}");
		}
		return mapPage(read(uri.encode().buildAndExpand(cursor == null ? new Object[0] : new Object[] {cursor}).toUri(), LIST));
	}

	private Page mapPage(PayoutPage page) {
		List<PayoutObservation> items = page.items() == null ? null : page.items().stream()
			.map(item -> item == null ? null : toObservation(item, false)).toList();
		return new Page(page.hasMore(), page.size(), page.nextCursor(), items);
	}

	private PayoutObservation toObservation(PayoutResponse response, boolean submission) {
		Status status = response.status() == null ? null : switch (response.status()) {
			case "REQUESTED" -> Status.ACCEPTED;
			case "IN_PROGRESS" -> Status.PROCESSING;
			case "COMPLETED" -> Status.SUCCEEDED;
			case "FAILED", "REJECTED" -> Status.FAILED;
			case "CANCELED" -> Status.CANCELED;
			default -> null;
		};
		PayoutAmount amount = response.amount();
		String providerStatus = submission && status != null && status.isTerminal() ? "REQUESTED" : response.status();
		return new PayoutObservation(response.id(), response.refPayoutId(), response.destination(),
			response.payoutDate(), amount == null ? null : amount.currency(), amount == null ? null : amount.value(),
			status, providerStatus, response.error() == null ? null : response.error().code());
	}

	private <T> T read(URI uri, TypeReference<PayoutEnvelope<T>> type) {
		try {
			String response = http.exchange(uri, HttpMethod.GET, new HttpEntity<>(headers()), String.class).getBody();
			PayoutEnvelope<T> envelope = json.readValue(response, type);
			T body = envelope == null ? null : envelope.entityBody();
			if (body == null) {
				throw new PayoutLookupException(PayoutErrorCode.PAYOUT_LOOKUP_INVALID_RESPONSE, Duration.ZERO, null);
			}
			return body;
		} catch (RestClientResponseException e) {
			throw new PayoutLookupException(PayoutErrorCode.PAYOUT_LOOKUP_FAILED, retryAfter(e), e);
		} catch (RestClientException e) {
			throw new PayoutLookupException(PayoutErrorCode.PAYOUT_LOOKUP_FAILED, Duration.ZERO, e);
		} catch (JsonProcessingException | IllegalArgumentException e) {
			throw new PayoutLookupException(PayoutErrorCode.PAYOUT_LOOKUP_INVALID_RESPONSE, Duration.ZERO, e);
		}
	}

	private HttpHeaders headers() {
		HttpHeaders headers = new HttpHeaders();
		headers.setBasicAuth(apiKey, "");
		return headers;
	}

	private Submission classify(RestClientResponseException response) {
		int status = response.getStatusCode().value();
		Duration retryAfter = retryAfter(response);
		String code = errorCode(response);
		if (status == 429) {
			return Submission.rateLimited(retryAfter);
		}
		if (status >= 500) {
			return Submission.transportFailure(code, retryAfter, retryAfter.isZero());
		}
		if (LOOKUP_FIRST.contains(code)) {
			return Submission.uncertain(code, retryAfter, false);
		}
		if (status >= 400 && status < 500 && REJECTED.contains(code)) {
			return new Submission(Submission.Outcome.REJECTED, List.of(), code, retryAfter, false);
		}
		return Submission.uncertain(code, retryAfter, retryAfter.isZero());
	}

	private String errorCode(RestClientResponseException response) {
		String body = response.getResponseBodyAsString();
		try {
			String decoded = body.startsWith("{") ? body : new PayoutEncryption(securityKey).decrypt(body);
			PayoutError error = json.readValue(decoded, PayoutError.class);
			if (error != null && error.code() != null && error.code().matches("[A-Z0-9_]{1,100}")) {
				return error.code();
			}
		} catch (JOSEException | ParseException | JsonProcessingException | IllegalArgumentException ignored) {
			// Without a recognized provider code, the submission remains uncertain.
		}
		return "HTTP_" + response.getStatusCode().value();
	}

	private static Duration retryAfter(RestClientResponseException response) {
		HttpHeaders headers = response.getResponseHeaders();
		String header = headers == null ? null : headers.getFirst(HttpHeaders.RETRY_AFTER);
		if (header == null) {
			return Duration.ZERO;
		}
		try {
			return Duration.ofSeconds(Math.max(0, Long.parseLong(header)));
		} catch (NumberFormatException e) {
			try {
				Duration delay = Duration.between(Instant.now(),
					ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
				return delay.isNegative() ? Duration.ZERO : delay;
			} catch (DateTimeParseException ignored) {
				return Duration.ZERO;
			}
		}
	}

}
