package jabaclass.payment.infrastructure.external.toss;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.payment.application.port.external.GatewayCancellationResult;
import jabaclass.payment.application.port.external.GatewayPaymentResult;
import jabaclass.payment.common.error.PaymentErrorCode;
import jabaclass.payment.common.error.PaymentException;
import lombok.RequiredArgsConstructor;

/** PG 응답 원문을 애플리케이션에서 사용하는 거래 사실로 변환한다. */
@Component
@RequiredArgsConstructor
public class TossPaymentResponseMapper {

	private final ObjectMapper objectMapper;

	public GatewayPaymentResult map(String responseBody) {
		if (responseBody == null || responseBody.isBlank()) {
			throw new PaymentException(PaymentErrorCode.PG_RESPONSE_INVALID);
		}
		try {
			JsonNode response = objectMapper.readTree(responseBody);
			if (!response.isObject() || !response.path("totalAmount").isNumber()) {
				throw new PaymentException(PaymentErrorCode.PG_RESPONSE_INVALID);
			}
			List<GatewayCancellationResult> cancellations = new ArrayList<>();
			for (JsonNode cancellation : response.path("cancels")) {
				if (!cancellation.path("cancelAmount").isNumber()) {
					throw new PaymentException(PaymentErrorCode.PG_RESPONSE_INVALID);
				}
				cancellations.add(new GatewayCancellationResult(
					cancellation.path("transactionKey").asText(),
					cancellation.path("cancelReason").asText(),
					cancellation.path("cancelStatus").asText(),
					cancellation.path("cancelAmount").decimalValue(),
					parseTime(cancellation.path("canceledAt").asText(null))
				));
			}
			return new GatewayPaymentResult(
				response.path("orderId").asText(),
				response.path("paymentKey").asText(),
				response.path("status").asText(),
				response.path("totalAmount").decimalValue(),
				parseTime(response.path("approvedAt").asText(null)),
				cancellations
			);
		} catch (JsonProcessingException | DateTimeParseException exception) {
			throw new PaymentException(PaymentErrorCode.PG_RESPONSE_INVALID, exception);
		}
	}

	private LocalDateTime parseTime(String value) {
		return value == null ? null
			: OffsetDateTime.parse(value).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
	}
}
