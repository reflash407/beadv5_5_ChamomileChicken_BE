package jabaclass.order.infrastructure.persistence;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import jabaclass.order.domain.model.OrderRefund;

public interface OrderRefundJpaRepository extends JpaRepository<OrderRefund, UUID> {
	Optional<OrderRefund> findByOrderId(UUID orderId);

	List<OrderRefund> findByStatusIn(Collection<OrderRefund.Status> statuses);
}
