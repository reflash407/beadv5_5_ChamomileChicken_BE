package jabaclass.settlement.infrastructure.persistence.adapter;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.settlement.SettlementTarget;
import jabaclass.settlement.domain.repository.SettlementTargetRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementTargetJpaRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class SettlementTargetRepositoryAdapter implements SettlementTargetRepository {

	private final SettlementTargetJpaRepository settlementTargetJpaRepository;

	@Override
	public List<SettlementTarget> findAllByIds(List<UUID> ids) {
		if (ids == null || ids.isEmpty()) {
			return List.of();
		}
		return settlementTargetJpaRepository.findByIdIn(ids);
	}

	@Override
	public SettlementTarget saveAndFlush(SettlementTarget target) {
		return settlementTargetJpaRepository.saveAndFlush(target);
	}

	@Override
	public Optional<SettlementTarget> findBySourceOperationId(String operationId) {
		return settlementTargetJpaRepository.findBySourceOperationId(operationId);
	}

	@Override
	public Optional<SettlementTarget> findBySourceEventId(UUID eventId) {
		return settlementTargetJpaRepository.findBySourceEventId(eventId);
	}
}
