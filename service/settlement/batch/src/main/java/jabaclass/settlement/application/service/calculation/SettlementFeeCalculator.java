package jabaclass.settlement.application.service.calculation;

import java.math.BigDecimal;
import java.math.RoundingMode;

import org.springframework.stereotype.Component;

@Component
public class SettlementFeeCalculator {

	public BigDecimal calculateFeeAmount(BigDecimal gross, BigDecimal rate) {
		return gross.multiply(rate).setScale(2, RoundingMode.DOWN);
	}
}
