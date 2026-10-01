package jabaclass.order.infrastructure.persistence;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Repository;

import jabaclass.order.domain.model.OrderRefund;
import jabaclass.order.domain.repository.OrderRefundRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class OrderRefundRepositoryAdapter implements OrderRefundRepository {

	private final OrderRefundJpaRepository repository;

	public OrderRefund save(OrderRefund entity) {
		return repository.saveAndFlush(entity);
	}

	public Optional<OrderRefund> findById(UUID id) {
		return repository.findById(id);
	}

	public Optional<OrderRefund> findByOrderId(UUID orderId) {
		return repository.findByOrderId(orderId);
	}

	public List<OrderRefund> findByStatusIn(Collection<OrderRefund.Status> statuses) {
		return repository.findByStatusIn(statuses);
	}
}
