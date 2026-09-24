package jabaclass.settlement.infrastructure.persistence;

import org.springframework.data.repository.Repository;

import jabaclass.settlement.domain.model.settlement.SettlementFeeStatement;
import jabaclass.settlement.domain.repository.SellerFeeStatementQuery;

public interface SellerFeeStatementJpaRepository
	extends Repository<SettlementFeeStatement, SettlementFeeStatement.Key>, SellerFeeStatementQuery {
}
