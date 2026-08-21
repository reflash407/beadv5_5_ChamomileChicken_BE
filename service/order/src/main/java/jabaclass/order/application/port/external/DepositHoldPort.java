package jabaclass.order.application.port.external;

import java.util.UUID;

import jabaclass.order.domain.model.Order;

public interface DepositHoldPort {
	UUID hold(Order order);
}
