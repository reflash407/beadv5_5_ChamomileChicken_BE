package jabaclass.settlement.infrastructure.persistence.adapter;

import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;
import jabaclass.settlement.domain.repository.SettlementTargetCalculationRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementTargetCalculationJpaRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class SettlementTargetCalculationRepositoryAdapter implements SettlementTargetCalculationRepository {

	private final SettlementTargetCalculationJpaRepository settlementTargetCalculationJpaRepository;

	@Override
	public Page<SettlementTargetCalculation> findBySettlementIdAndSellerId(
		UUID settlementId, UUID sellerId, Pageable pageable) {
		return settlementTargetCalculationJpaRepository.findBySettlementIdAndSellerId(settlementId, sellerId, pageable);
	}
}
