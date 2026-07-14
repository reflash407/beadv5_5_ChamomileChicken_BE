package jabaclass.product.domain.model;

import java.math.BigDecimal;
import java.util.UUID;

/** Product가 확정한 가격 결과. 정책이 바뀌어도 예약 원거래의 이 값은 변경하지 않는다. */
public record ProductPriceQuote(
	BigDecimal unitPrice,
	BigDecimal originalAmount,
	BigDecimal sellerDiscountAmount,
	BigDecimal platformDiscountAmount,
	BigDecimal sellerGrossAmount,
	BigDecimal customerPayableAmount,
	UUID sellerPolicyId,
	UUID platformPolicyId) {
}
