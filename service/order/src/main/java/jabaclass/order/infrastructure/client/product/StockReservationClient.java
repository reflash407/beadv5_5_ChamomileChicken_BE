package jabaclass.order.infrastructure.client.product;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import jabaclass.order.common.error.BusinessException;
import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.application.dto.StockReservationSnapshot;
import jabaclass.order.application.exception.OrderResourceRejectedException;
import jabaclass.order.application.port.external.StockReservationPort;
import jabaclass.order.domain.model.Order;
import jabaclass.order.infrastructure.client.product.dto.StockReservationRequestDto;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class StockReservationClient implements StockReservationPort {

	private final RestTemplate restTemplate;

	@Value("${external.products.base-url:http://localhost:9004}")
	private String productBaseUrl;

	@Override
	public StockReservationSnapshot reserve(Order order) {
		StockReservationSnapshot response;
		try {
			response = restTemplate.postForObject(
				productBaseUrl + "/api/v1/products/internal/stock-reservations",
				new StockReservationRequestDto(
					order.getId(),
					order.getUserId(),
					order.getProductScheduleId(),
					order.getQuantity(),
					order.getPaymentDeadline(),
					order.getProductId()
				),
				StockReservationSnapshot.class);
		} catch (HttpClientErrorException exception) {
			if (isResourceRejected(exception)) {
				throw new OrderResourceRejectedException(OrderErrorCode.ORDER_PRODUCT_NOT_AVAILABLE, exception);
			}
			throw exception;
		}
		if (response == null || !order.getId().equals(response.reservationId())
			|| !order.getProductScheduleId().equals(response.scheduleId())
			|| order.getQuantity() != response.quantity()
			|| (!"RESERVED".equals(response.status()) && !"CONFIRMED".equals(response.status()))) {
			throw new BusinessException(OrderErrorCode.ORDER_RESERVATION_SNAPSHOT_INVALID);
		}
		return response;
	}

	private boolean isResourceRejected(HttpClientErrorException error) {
		return error.getStatusCode() == HttpStatus.BAD_REQUEST
			|| error.getStatusCode() == HttpStatus.NOT_FOUND
			|| error.getStatusCode() == HttpStatus.CONFLICT;
	}
}
