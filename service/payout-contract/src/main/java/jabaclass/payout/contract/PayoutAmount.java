package jabaclass.payout.contract;

import java.math.BigDecimal;

public record PayoutAmount(String currency, BigDecimal value) {
}
