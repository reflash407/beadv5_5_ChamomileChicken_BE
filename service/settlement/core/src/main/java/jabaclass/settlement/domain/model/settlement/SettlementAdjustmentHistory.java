package jabaclass.settlement.domain.model.settlement;

import java.math.BigDecimal;
import java.util.UUID;

import jabaclass.settlement.domain.model.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** 누락분을 반영한 청크의 정산별 증감 이력. */
@Entity
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "settlement_adjustment_history", indexes = {
	@Index(name = "idx_settlement_adjustment_history_settlement", columnList = "settlement_id, created_at")
})
public class SettlementAdjustmentHistory extends BaseEntity {

	@Column(nullable = false)
	private UUID settlementId;
	@Column(nullable = false)
	private UUID runId;
	@Column(nullable = false)
	private boolean newSettlement;
	@Column(nullable = false, precision = 19, scale = 2)
	private BigDecimal previousAmount;
	@Column(nullable = false, precision = 19, scale = 2)
	private BigDecimal adjustedAmount;
	@Column(nullable = false, precision = 19, scale = 2)
	private BigDecimal grossDelta;
	@Column(nullable = false, precision = 19, scale = 2)
	private BigDecimal feeDelta;
	@Column(nullable = false)
	private long calculationCountDelta;
}
