package jabaclass.order.domain.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jabaclass.order.domain.model.OrderRefund;

public interface OrderRefundRepository {
	OrderRefund save(OrderRefund entity);

	Optional<OrderRefund> findById(UUID id);

	Optional<OrderRefund> findByOrderId(UUID orderId);

	List<OrderRefund> findByStatusIn(Collection<OrderRefund.Status> statuses);
}
