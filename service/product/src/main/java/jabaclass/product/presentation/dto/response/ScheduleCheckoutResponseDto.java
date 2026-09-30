package jabaclass.product.presentation.dto.response;

import java.time.LocalDateTime;
import java.util.UUID;

public record ScheduleCheckoutResponseDto(
	UUID productId,
	UUID sellerId,
	String productName,
	UUID scheduleId,
	LocalDateTime classStartAt,
	int quantity,
	int remainingCount,
	ProductPriceQuoteResponseDto price
) {
}
