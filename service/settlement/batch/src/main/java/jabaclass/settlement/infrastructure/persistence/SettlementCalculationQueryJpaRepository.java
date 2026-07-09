package jabaclass.settlement.infrastructure.persistence;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import jabaclass.settlement.application.dto.calculation.OriginalPaymentCalculation;
import jabaclass.settlement.domain.model.settlement.SettlementTarget;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;

public interface SettlementCalculationQueryJpaRepository extends Repository<SettlementTarget, UUID> {

	@Query("""
		SELECT NEW jabaclass.settlement.application.dto.calculation.OriginalPaymentCalculation(
			c, t.orderId, t.paymentId, t.productId, t.occurredAt, t.quantity
		)
		FROM SettlementTarget t
		JOIN SettlementTargetCalculation c ON c.settlementTargetId = t.id
		WHERE t.targetType = :targetType AND t.paymentId IN :paymentIds
		""")
	List<OriginalPaymentCalculation> findOriginalPayments(
		@Param("targetType") SettlementTargetType targetType,
		@Param("paymentIds") Set<UUID> paymentIds
	);
}
