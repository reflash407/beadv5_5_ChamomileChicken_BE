package jabaclass.order.application.service;

import java.math.BigDecimal;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.application.port.external.DepositBalancePort;
import jabaclass.order.application.port.external.ProductPricePort;
import jabaclass.order.common.error.BusinessException;
import jabaclass.order.domain.model.CheckoutAmounts;
import jabaclass.order.domain.model.OrderPriceSnapshot;
import jabaclass.order.presentation.dto.request.CheckoutQuoteRequestDto;
import jabaclass.order.presentation.dto.response.CheckoutQuoteResponseDto;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class CheckoutQuoteService {

	private final ProductPricePort prices;
	private final DepositBalancePort deposits;

	public CheckoutQuoteResponseDto quote(UUID userId, CheckoutQuoteRequestDto request) {
		OrderPriceSnapshot price = getPrice(request);
		CheckoutAmounts amounts = CheckoutAmounts.calculate(
			price, request.productId(), request.productScheduleId(), request.quantity(), request.depositAmount()
		);
		BigDecimal maxUsableDeposit = getBalance(userId).min(price.customerPayableAmount());
		if (amounts.depositAmount().compareTo(maxUsableDeposit) > 0) {
			throw new BusinessException(OrderErrorCode.ORDER_DEPOSIT_NOT_AVAILABLE);
		}
		return new CheckoutQuoteResponseDto(
			price.unitPrice(), price.originalAmount(), price.sellerDiscountAmount(), price.platformDiscountAmount(),
			price.customerPayableAmount(), maxUsableDeposit, amounts.depositAmount(), amounts.pgAmount(),
			amounts.totalAmount(), amounts.roundingAdjustmentAmount()
		);
	}

	private OrderPriceSnapshot getPrice(CheckoutQuoteRequestDto request) {
		try {
			return prices.quote(request.productScheduleId(), request.quantity());
		} catch (RestClientException e) {
			throw new BusinessException(OrderErrorCode.EXTERNAL_PRODUCT_ERROR, e);
		}
	}

	private BigDecimal getBalance(UUID userId) {
		try {
			return deposits.getBalance(userId);
		} catch (RestClientException e) {
			throw new BusinessException(OrderErrorCode.EXTERNAL_DEPOSIT_ERROR, e);
		}
	}
}
