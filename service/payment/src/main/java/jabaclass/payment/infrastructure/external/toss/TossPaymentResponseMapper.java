package jabaclass.payment.infrastructure.external.toss;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.payment.application.port.external.GatewayCancellationResult;
import jabaclass.payment.application.port.external.GatewayPaymentResult;
import lombok.RequiredArgsConstructor;

/** PG 응답 원문을 애플리케이션에서 사용하는 거래 사실로 변환한다. */
@Component
@RequiredArgsConstructor
public class TossPaymentResponseMapper {

	private final ObjectMapper objectMapper;

	public GatewayPaymentResult map(String responseBody) {
		try {
			JsonNode response = objectMapper.readTree(responseBody);
			List<GatewayCancellationResult> cancellations = new ArrayList<>();
			for (JsonNode cancellation : response.path("cancels")) {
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
		} catch (Exception exception) {
			throw new IllegalStateException("PG 조회 응답 해석 실패", exception);
		}
	}

	private LocalDateTime parseTime(String value) {
		return value == null ? null :
			OffsetDateTime.parse(value).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
	}
}
