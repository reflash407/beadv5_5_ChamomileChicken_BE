package jabaclass.settlement.domain.model.settlement;

import java.math.BigDecimal;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "settlement_offset_results")
public class SettlementOffsetResult {

	@Id
	private UUID settlementId;

	@Column(nullable = false, precision = 19, scale = 2)
	private BigDecimal payoutAmount;

	public SettlementOffsetResult(UUID settlementId, BigDecimal payoutAmount) {
		this.settlementId = settlementId;
		this.payoutAmount = payoutAmount;
	}
}
