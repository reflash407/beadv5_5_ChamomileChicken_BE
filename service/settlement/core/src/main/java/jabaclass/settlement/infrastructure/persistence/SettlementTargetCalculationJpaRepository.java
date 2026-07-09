package jabaclass.settlement.infrastructure.persistence;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;

public interface SettlementTargetCalculationJpaRepository extends JpaRepository<SettlementTargetCalculation, UUID> {

	Optional<SettlementTargetCalculation> findBySettlementTargetId(UUID targetId);

	List<SettlementTargetCalculation> findAllBySettlementTargetIdIn(Set<UUID> targetIds);

	List<SettlementTargetCalculation> findBySettlementMonth(String month);

	Page<SettlementTargetCalculation> findBySettlementIdAndSellerId(UUID settlementId, UUID sellerId,
		Pageable pageable);
}
