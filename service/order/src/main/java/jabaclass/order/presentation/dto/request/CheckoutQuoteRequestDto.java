package jabaclass.order.presentation.dto.request;

import java.math.BigDecimal;
import java.util.UUID;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Null;
import jakarta.validation.constraints.Positive;

public record CheckoutQuoteRequestDto(
	@NotNull UUID productId,
	@NotNull UUID productScheduleId,
	@NotNull @Positive Integer quantity,
	@NotNull @DecimalMin("0") @Digits(integer = 17, fraction = 2) BigDecimal depositAmount,
	@Null(message = "현재 주문에서는 선택형 쿠폰을 사용할 수 없습니다.") UUID couponId
) {
}
