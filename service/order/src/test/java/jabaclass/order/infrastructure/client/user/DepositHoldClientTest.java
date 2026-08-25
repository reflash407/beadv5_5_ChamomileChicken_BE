package jabaclass.order.infrastructure.client.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import jabaclass.order.common.error.BusinessException;
import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.domain.model.Order;
import jabaclass.order.infrastructure.client.user.dto.DepositHoldRequestDto;
import jabaclass.order.infrastructure.client.user.dto.DepositHoldResponseDto;

class DepositHoldClientTest {

	private final RestTemplate restTemplate = mock(RestTemplate.class);
	private final DepositHoldClient client = new DepositHoldClient(restTemplate);
	private final Order order = mock(Order.class);
	private final UUID orderId = UUID.randomUUID();
	private final UUID userId = UUID.randomUUID();
	private final BigDecimal depositAmount = new BigDecimal("100.00");
	private final Instant paymentDeadline = Instant.parse("2026-11-11T12:00:00Z");

	@BeforeEach
	void setUp() {
		ReflectionTestUtils.setField(client, "userBaseUrl", "http://user-service");
		when(order.getId()).thenReturn(orderId);
		when(order.getUserId()).thenReturn(userId);
		when(order.getDepositAmount()).thenReturn(depositAmount);
		when(order.getPaymentDeadline()).thenReturn(paymentDeadline);
	}

	@ParameterizedTest
	@ValueSource(strings = {"HELD", "CAPTURED"})
	void rejectsResponseWithDifferentAmount(String status) {
		respondWith(status, new BigDecimal("99.99"));

		assertThatThrownBy(() -> client.hold(order))
			.isInstanceOfSatisfying(BusinessException.class,
				error -> assertThat(error.getErrorCode()).isEqualTo(
					OrderErrorCode.ORDER_DEPOSIT_RESPONSE_INVALID))
			.hasMessage("예치금 작업 응답 불일치");
	}

	@ParameterizedTest
	@ValueSource(strings = {"HELD", "CAPTURED"})
	void returnsHoldIdWhenAmountsMatchAtDifferentScales(String status) {
		respondWith(status, new BigDecimal("100"));

		assertThat(client.hold(order)).isEqualTo(orderId);
	}

	private void respondWith(String status, BigDecimal amount) {
		when(restTemplate.postForObject(
			"http://user-service/api/v1/deposits/internal/holds",
			new DepositHoldRequestDto(orderId, userId, depositAmount, paymentDeadline, null),
			DepositHoldResponseDto.class
		)).thenReturn(new DepositHoldResponseDto(orderId, status, amount));
	}
}
