package jabaclass.order.application.port.external;

import java.math.BigDecimal;
import java.util.UUID;

public interface DepositBalancePort {
	BigDecimal getBalance(UUID userId);
}
