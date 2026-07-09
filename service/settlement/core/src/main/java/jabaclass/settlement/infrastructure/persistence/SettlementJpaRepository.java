package jabaclass.settlement.infrastructure.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jakarta.persistence.LockModeType;

public interface SettlementJpaRepository extends JpaRepository<Settlement, UUID> {
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select s from Settlement s where s.id=:id")
	Optional<Settlement> lock(UUID id);

	@Query("select count(s)>0 from Settlement s where s.sellerId=:sellerId and s.settlementMonth<=:month and s.settlementAmount<0 and s.status<>jabaclass.settlement.domain.model.settlement.SettlementStatus.COMPLETED")
	boolean existsUnresolvedNegative(UUID sellerId, String month);

	Page<Settlement> findBySellerIdAndStatusNot(UUID sellerId, SettlementStatus status, Pageable pageable);

	List<Settlement> findBySettlementMonth(String settlementMonth);

	List<Settlement> findBySettlementMonthAndStatusNot(String settlementMonth, SettlementStatus status);

	List<Settlement> findBySettlementMonthAndStatus(
		String settlementMonth, SettlementStatus status);
}
