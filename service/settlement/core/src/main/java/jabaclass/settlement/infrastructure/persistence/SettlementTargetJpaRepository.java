package jabaclass.settlement.infrastructure.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import jabaclass.settlement.domain.model.settlement.SettlementTarget;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;

public interface SettlementTargetJpaRepository extends JpaRepository<SettlementTarget, UUID> {

	Optional<SettlementTarget> findBySourceEventId(UUID eventId);

	Optional<SettlementTarget> findBySourceOperationId(String operationId);

	Optional<SettlementTarget> findByOrderIdAndTargetType(UUID orderId, SettlementTargetType type);

	List<SettlementTarget> findByIdIn(List<UUID> ids);
}
