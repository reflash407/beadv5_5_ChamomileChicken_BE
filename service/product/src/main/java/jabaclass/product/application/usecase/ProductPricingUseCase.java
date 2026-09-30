package jabaclass.product.application.usecase;

import java.util.UUID;

import jabaclass.product.presentation.dto.response.ProductPriceQuoteResponseDto;
import jabaclass.product.presentation.dto.response.ScheduleCheckoutResponseDto;

public interface ProductPricingUseCase {
	ProductPriceQuoteResponseDto get(UUID productId, int quantity);

	ScheduleCheckoutResponseDto checkout(UUID scheduleId, int quantity);
}
