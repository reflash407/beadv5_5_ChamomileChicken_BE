package jabaclass.order.infrastructure.client.user;

import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import jabaclass.order.common.error.BusinessException;
import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.application.exception.OrderResourceRejectedException;
import jabaclass.order.application.port.external.DepositHoldPort;
import jabaclass.order.domain.model.Order;
import jabaclass.order.infrastructure.client.user.dto.DepositHoldRequestDto;
import jabaclass.order.infrastructure.client.user.dto.DepositHoldResponseDto;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class DepositHoldClient implements DepositHoldPort {

	private final RestTemplate restTemplate;

	@Value("${external.deposits.base-url:http://localhost:9003}")
	private String userBaseUrl;

	@Override
	public UUID hold(Order order) {
		DepositHoldResponseDto response;
		try {
			response = restTemplate.postForObject(userBaseUrl + "/api/v1/deposits/internal/holds",
				new DepositHoldRequestDto(
					order.getId(),
					order.getUserId(),
					order.getDepositAmount(),
					order.getPaymentDeadline(),
					null
				), DepositHoldResponseDto.class);
		} catch (HttpClientErrorException exception) {
			if (Set.of(400, 404, 409).contains(exception.getStatusCode().value())) {
				throw new OrderResourceRejectedException(OrderErrorCode.ORDER_DEPOSIT_NOT_AVAILABLE, exception);
			}
			throw exception;
		}
		if (response == null
			|| !order.getId().equals(response.holdId())
			|| response.amount() == null
			|| order.getDepositAmount().compareTo(response.amount()) != 0) {
			throw new BusinessException(OrderErrorCode.ORDER_DEPOSIT_RESPONSE_INVALID);
		}
		if (!"HELD".equals(response.status()) && !"CAPTURED".equals(response.status())) {
			throw new BusinessException(OrderErrorCode.ORDER_DEPOSIT_HOLD_NOT_CONFIRMED);
		}
		return response.holdId();
	}
}
