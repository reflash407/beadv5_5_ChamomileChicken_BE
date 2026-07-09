package jabaclass.settlement.domain.repository;

import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;

/** 계산 생성·합산은 JDBC 저장소가 담당하고, 이 계약은 판매자 상세 조회에 사용한다. */
public interface SettlementTargetCalculationRepository {

	Page<SettlementTargetCalculation> findBySettlementIdAndSellerId(
		UUID settlementId, UUID sellerId, Pageable pageable);
}
