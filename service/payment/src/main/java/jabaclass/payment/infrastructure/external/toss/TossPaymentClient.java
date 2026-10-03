package jabaclass.payment.infrastructure.external.toss;

import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import jabaclass.payment.application.port.external.GatewayPaymentResult;
import jabaclass.payment.application.port.external.PaymentGatewayPort;
import jabaclass.payment.application.port.external.PaymentGatewayRejectedException;
import jabaclass.payment.common.error.PaymentErrorCode;
import jabaclass.payment.common.error.PaymentException;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class TossPaymentClient implements PaymentGatewayPort {

	private final RestTemplate restTemplate;
	private final TossPaymentResponseMapper tossPaymentResponseMapper;

	@Value("${toss.secret-key}")
	private String secretKey;

	@Override
	public void confirm(String paymentKey, String orderId, int amount) {

		String url = "https://api.tosspayments.com/v1/payments/confirm";

		HttpHeaders headers = new HttpHeaders();
		headers.setBasicAuth(secretKey, "");
		headers.setContentType(MediaType.APPLICATION_JSON);

		Map<String, Object> body =
			Map.of(
				"paymentKey",
				paymentKey,
				"orderId",
				orderId,
				"amount",
				amount
			);

		HttpEntity<Map<String, Object>> request = new HttpEntity<>(body, headers);

		try {
			restTemplate.postForEntity(url, request, String.class);
		} catch (HttpClientErrorException e) {
			// 이미 처리된 결제는 성공으로 간주 (멱등 처리)
			if (e.getResponseBodyAsString().contains("ALREADY_PROCESSED_PAYMENT")) {
				return;
			}
			throw new PaymentGatewayRejectedException("PG 결제 승인 거절", e);
		} catch (RestClientException e) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_CONFIRM_FAILED, e);
		}
	}

	@Override
	public GatewayPaymentResult lookup(String paymentKey) {
		HttpHeaders headers = new HttpHeaders();
		headers.setBasicAuth(secretKey, "");
		String responseBody;
		try {
			responseBody = restTemplate.exchange(
				"https://api.tosspayments.com/v1/payments/{key}",
				HttpMethod.GET,
				new HttpEntity<>(headers),
				String.class,
				paymentKey
			).getBody();
		} catch (RestClientException exception) {
			throw new PaymentException(PaymentErrorCode.PG_LOOKUP_FAILED, exception);
		}
		return tossPaymentResponseMapper.map(responseBody);
	}

	@Override
	public void refund(String paymentKey, int cancelAmount, String idempotencyKey) {
		String url = "https://api.tosspayments.com/v1/payments/" + paymentKey + "/cancel";

		HttpHeaders headers = new HttpHeaders();
		headers.setBasicAuth(secretKey, "");
		headers.setContentType(MediaType.APPLICATION_JSON);
		// 동일 키로 재시도 시 Toss가 이전 결과를 그대로 반환 — 타임아웃 후 재시도 시 이중 환불 방지
		headers.set("Idempotency-Key", idempotencyKey);

		Map<String, Object> body =
			Map.of(
				"cancelReason",
				"order refund:" + idempotencyKey,
				"cancelAmount",
				cancelAmount
			);

		HttpEntity<Map<String, Object>> request = new HttpEntity<>(body, headers);

		try {
			restTemplate.postForEntity(url, request, String.class);
		} catch (HttpClientErrorException e) {
			throw new PaymentGatewayRejectedException("PG 취소 거절", e);
		} catch (RestClientException e) {
			throw new PaymentException(PaymentErrorCode.PAYMENT_REFUND_FAILED, e);
		}
	}
}
