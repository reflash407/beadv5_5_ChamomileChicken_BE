package jabaclass.settlement.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jabaclass.settlement.domain.model.settlement.SettlementTarget;

public interface SettlementTargetRepository {

	List<SettlementTarget> findAllByIds(List<UUID> ids);

	SettlementTarget saveAndFlush(SettlementTarget target);

	Optional<SettlementTarget> findBySourceOperationId(String operationId);

	Optional<SettlementTarget> findBySourceEventId(UUID eventId);
}
