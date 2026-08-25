package jabaclass.order.application.port.external;

import java.util.UUID;

import jabaclass.order.domain.model.OrderPriceSnapshot;

public interface ProductPricePort {
	OrderPriceSnapshot quote(UUID scheduleId, int quantity);
}
