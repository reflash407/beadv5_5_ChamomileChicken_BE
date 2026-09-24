package jabaclass.settlement.domain.repository;

import java.util.List;
import java.util.UUID;

import jabaclass.settlement.domain.model.settlement.SettlementFeeStatement;

public interface SellerFeeStatementQuery {

	List<SettlementFeeStatement> findBySettlementIdOrderByRateMicros(UUID settlementId);
}
