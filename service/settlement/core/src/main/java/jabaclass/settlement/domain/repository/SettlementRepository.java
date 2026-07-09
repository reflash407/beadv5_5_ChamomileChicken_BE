package jabaclass.settlement.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;

public interface SettlementRepository {

	Optional<Settlement> findById(UUID settlementId);

	Optional<Settlement> lock(UUID settlementId);

	boolean existsUnresolvedNegative(UUID sellerId, String month);

	Page<Settlement> findBySellerId(UUID sellerId, Pageable pageable);

	List<Settlement> findBySettlementMonth(String settlementMonth);

	List<Settlement> findBySettlementMonthAndStatus(String settlementMonth, SettlementStatus status);
}
