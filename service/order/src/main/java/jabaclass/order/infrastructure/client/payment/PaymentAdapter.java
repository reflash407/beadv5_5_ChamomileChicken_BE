package jabaclass.order.infrastructure.client.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import jabaclass.order.application.dto.InternalRefundResponseDto;
import jabaclass.order.application.dto.PaymentPrepareResponseDto;
import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.application.port.external.PaymentPort;
import jabaclass.order.common.error.BusinessException;
import jabaclass.order.infrastructure.client.payment.dto.InternalRefundRequestDto;
import jabaclass.order.infrastructure.client.payment.dto.PaymentPrepareRequestDto;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class PaymentAdapter implements PaymentPort {

	private final RestTemplate restTemplate;

	@Value("${external.payments.base-url:http://localhost:9001}")
	private String paymentBaseUrl;

	@Override
	public PaymentPrepareResponseDto prepare(
		UUID orderId,
		BigDecimal pgAmount,
		String paymentMethod,
		Instant deadline
	) {
		PaymentPrepareResponseDto response;
		try {
			response =
				restTemplate.postForObject(
					paymentBaseUrl + "/api/v1/payments/internal/prepare",
					new PaymentPrepareRequestDto(
						orderId,
						pgAmount,
						paymentMethod,
						deadline
					),
					PaymentPrepareResponseDto.class);
		} catch (HttpClientErrorException e) {
			throw e;
		} catch (RestClientException e) {
			throw new PaymentPreparationUnknownException("결제 준비 결과를 확인할 수 없습니다.", e);
		}
		if (response == null
			|| response.paymentId() == null
			|| !orderId.equals(response.orderId())
			|| response.pgAmount() == null
			|| response.pgAmount().compareTo(pgAmount) != 0
			|| (!"READY".equals(response.status()) && !"PAID".equals(response.status()))) {
			throw new PaymentPreparationUnknownException("결제 준비 응답이 올바르지 않습니다.", null);
		}
		return response;
	}

	@Override
	public InternalRefundResponseDto cancel(
		UUID orderId,
		UUID paymentId,
		BigDecimal pgRefundAmount,
		UUID cancellationId
	) {
		InternalRefundResponseDto response =
			restTemplate.postForObject(
				paymentBaseUrl + "/api/v1/payments/internal/refunds",
				new InternalRefundRequestDto(
					orderId,
					paymentId,
					pgRefundAmount,
					cancellationId
				),
				InternalRefundResponseDto.class);
		if (response == null
			|| response.refundId() == null
			|| !paymentId.equals(response.paymentId())
			|| response.pgRefundAmount() == null
			|| response.pgRefundAmount().compareTo(pgRefundAmount) != 0) {
			throw new BusinessException(OrderErrorCode.EXTERNAL_PAYMENT_ERROR);
		}
		return response;
	}

	@Override
	public PaymentPrepareResponseDto get(UUID orderId) {
		return restTemplate.getForObject(
			paymentBaseUrl + "/api/v1/payments/internal/orders/" + orderId,
			PaymentPrepareResponseDto.class);
	}

	@Override
	public PaymentPrepareResponseDto expire(
		UUID orderId, BigDecimal amount, Instant deadline) {
		return restTemplate.postForObject(
			paymentBaseUrl + "/api/v1/payments/internal/expire",
			new PaymentPrepareRequestDto(
				orderId,
				amount,
				null,
				deadline
			),
			PaymentPrepareResponseDto.class);
	}
}
