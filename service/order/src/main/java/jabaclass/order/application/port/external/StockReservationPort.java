package jabaclass.order.application.port.external;

import jabaclass.order.application.dto.StockReservationSnapshot;
import jabaclass.order.domain.model.Order;

public interface StockReservationPort {
	StockReservationSnapshot reserve(Order order);
}
