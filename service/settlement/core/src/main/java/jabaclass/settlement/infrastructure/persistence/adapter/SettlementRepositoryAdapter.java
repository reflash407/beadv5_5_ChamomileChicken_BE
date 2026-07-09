package jabaclass.settlement.infrastructure.persistence.adapter;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Repository;

import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.SettlementRepository;
import jabaclass.settlement.infrastructure.persistence.SettlementJpaRepository;
import lombok.RequiredArgsConstructor;

@Repository
@RequiredArgsConstructor
public class SettlementRepositoryAdapter implements SettlementRepository {

	private final SettlementJpaRepository settlementJpaRepository;

	@Override
	public Optional<Settlement> findById(UUID settlementId) {
		return settlementJpaRepository.findById(settlementId);
	}

	@Override
	public Optional<Settlement> lock(UUID id) {
		return settlementJpaRepository.lock(id);
	}

	@Override
	public boolean existsUnresolvedNegative(UUID seller, String month) {
		return settlementJpaRepository.existsUnresolvedNegative(seller, month);
	}

	@Override
	public Page<Settlement> findBySellerId(UUID sellerId, Pageable pageable) {
		return settlementJpaRepository.findBySellerIdAndStatusNot(sellerId, SettlementStatus.PREPARING, pageable);
	}

	@Override
	public List<Settlement> findBySettlementMonth(String settlementMonth) {
		return settlementJpaRepository.findBySettlementMonthAndStatusNot(settlementMonth, SettlementStatus.PREPARING);
	}

	@Override
	public List<Settlement> findBySettlementMonthAndStatus(String settlementMonth, SettlementStatus status) {
		return settlementJpaRepository.findBySettlementMonthAndStatus(settlementMonth, status);
	}
}
