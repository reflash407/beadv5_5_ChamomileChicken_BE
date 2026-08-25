package jabaclass.order.presentation.dto.request;

import java.math.BigDecimal;
import java.util.UUID;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Null;
import jakarta.validation.constraints.Positive;

public record CreateOrderRequestDto(
	@NotNull UUID productId,
	@NotNull UUID productScheduleId,
	@NotNull @Positive Integer quantity,
	@NotNull @DecimalMin(value = "0.0") BigDecimal productPrice,
	@NotNull @DecimalMin(value = "0.0") BigDecimal depositAmount,
	@NotNull @DecimalMin(value = "0") @Digits(integer = 10, fraction = 2) BigDecimal expectedPgAmount,
	@Null(message = "현재 주문에서는 선택형 쿠폰을 사용할 수 없습니다.") UUID couponId,
	String paymentMethod,
	@NotBlank String requestKey) {
}
