package jabaclass.payment.application.port.external;

import java.math.BigDecimal;
import java.util.UUID;

public interface OrderPort {
	boolean validateOrder(
		UUID orderId,
		UUID paymentId,
		UUID userId,
		BigDecimal pgAmount
	);
}
