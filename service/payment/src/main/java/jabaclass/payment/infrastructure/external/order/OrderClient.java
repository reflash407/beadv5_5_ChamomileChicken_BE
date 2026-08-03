package jabaclass.payment.infrastructure.external.order;

import java.math.BigDecimal;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import jabaclass.payment.application.port.external.OrderPort;
import jabaclass.payment.common.error.PaymentErrorCode;
import jabaclass.payment.common.error.PaymentException;
import jabaclass.payment.infrastructure.external.order.dto.OrderValidationResponse;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class OrderClient implements OrderPort {

	private final RestTemplate restTemplate;

	@Value("${order.service.url}")
	private String baseUrl;

	@Override
	public boolean validateOrder(
		UUID orderId,
		UUID paymentId,
		UUID userId,
		BigDecimal pgAmount
	) {
		String url =
			baseUrl
				+ "/api/v1/orders/"
				+ orderId
				+ "/payment-amount/validate"
				+ "?paymentId="
				+ paymentId
				+ "&userId="
				+ userId
				+ "&amount="
				+ pgAmount;
		OrderValidationResponse response =
			restTemplate.getForObject(url, OrderValidationResponse.class);
		if (response == null) {
			throw new PaymentException(PaymentErrorCode.ORDER_RESPONSE_INVALID);
		}
		return response.valid();
	}

}
