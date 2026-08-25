package jabaclass.order.infrastructure.client.product;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.application.exception.OrderResourceRejectedException;
import jabaclass.order.application.port.external.ProductPricePort;
import jabaclass.order.common.error.BusinessException;
import jabaclass.order.domain.model.OrderPriceSnapshot;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class ProductPriceClient implements ProductPricePort {

	private final RestTemplate restTemplate;

	@Value("${external.products.base-url:http://localhost:9004}")
	private String productBaseUrl;

	@Override
	public OrderPriceSnapshot quote(UUID scheduleId, int quantity) {
		ProductCheckout response;
		try {
			response = restTemplate.getForObject(
				productBaseUrl + "/api/v1/products/schedules/{scheduleId}/checkout?quantity={quantity}",
				ProductCheckout.class, scheduleId, quantity
			);
		} catch (HttpClientErrorException exception) {
			if (exception.getStatusCode() == HttpStatus.BAD_REQUEST
				|| exception.getStatusCode() == HttpStatus.NOT_FOUND
				|| exception.getStatusCode() == HttpStatus.CONFLICT) {
				throw new OrderResourceRejectedException(OrderErrorCode.ORDER_PRODUCT_NOT_AVAILABLE, exception);
			}
			throw exception;
		}
		if (response == null || response.price() == null || response.classStartAt() == null) {
			throw new BusinessException(OrderErrorCode.EXTERNAL_PRODUCT_ERROR);
		}
		ProductPrice price = response.price();
		return new OrderPriceSnapshot(
			response.productId(), response.sellerId(), response.scheduleId(), response.productName(),
			response.classStartAt(), response.quantity(), price.unitPrice(), price.originalAmount(),
			price.sellerDiscountAmount(), price.platformDiscountAmount(), price.sellerGrossAmount(),
			price.customerPayableAmount()
		);
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record ProductCheckout(
		UUID productId, UUID sellerId, UUID scheduleId, String productName,
		LocalDateTime classStartAt, int quantity, ProductPrice price
	) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record ProductPrice(
		BigDecimal unitPrice, BigDecimal originalAmount, BigDecimal sellerDiscountAmount,
		BigDecimal platformDiscountAmount, BigDecimal sellerGrossAmount, BigDecimal customerPayableAmount
	) {
	}
}
