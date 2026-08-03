package jabaclass.payment.presentation.dto.request;

import java.math.BigDecimal;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

public record InternalRefundRequestDto(
	UUID orderId,
	UUID paymentId,
	BigDecimal pgRefundAmount,
	@JsonProperty("orderCancellationId") UUID orderRefundId
) {
}
