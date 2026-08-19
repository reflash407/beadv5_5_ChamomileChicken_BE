package jabaclass.order.infrastructure.client.user;

import java.math.BigDecimal;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.application.port.external.DepositBalancePort;
import jabaclass.order.common.error.BusinessException;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class DepositBalanceClient implements DepositBalancePort {

	private final RestTemplate restTemplate;

	@Value("${external.deposits.base-url:http://localhost:9003}")
	private String userBaseUrl;

	@Override
	public BigDecimal getBalance(UUID userId) {
		HttpHeaders headers = new HttpHeaders();
		headers.set("X-User-Id", userId.toString());
		DepositBalance response = restTemplate.exchange(
			userBaseUrl + "/api/v1/deposits/me",
			HttpMethod.GET, new HttpEntity<Void>(headers), DepositBalance.class
		).getBody();
		if (response == null || !userId.equals(response.userId())
			|| response.balance() == null || response.balance().signum() < 0) {
			throw new BusinessException(OrderErrorCode.EXTERNAL_DEPOSIT_ERROR);
		}
		return response.balance();
	}

	private record DepositBalance(UUID userId, BigDecimal balance) {
	}
}
