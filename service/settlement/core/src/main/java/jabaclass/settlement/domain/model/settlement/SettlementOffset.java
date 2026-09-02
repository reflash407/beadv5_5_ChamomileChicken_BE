package jabaclass.settlement.domain.model.settlement;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(
	name = "settlement_offsets",
	indexes = @Index(name = "idx_settlement_offsets_credit", columnList = "credit_settlement_id"),
	uniqueConstraints = @UniqueConstraint(
		name = "uk_settlement_offset_pair", columnNames = {"debt_settlement_id", "credit_settlement_id"})
)
public class SettlementOffset {

	@Id
	private UUID id;

	@Column(nullable = false, updatable = false)
	private UUID debtSettlementId;

	@Column(nullable = false, updatable = false)
	private UUID creditSettlementId;

	@Column(nullable = false, updatable = false, precision = 19, scale = 2)
	private BigDecimal amount;

	@Column(nullable = false, updatable = false)
	private Instant appliedAt;

	public SettlementOffset(UUID debtSettlementId, UUID creditSettlementId, BigDecimal amount, Instant appliedAt) {
		this.id = UUID.randomUUID();
		this.debtSettlementId = debtSettlementId;
		this.creditSettlementId = creditSettlementId;
		this.amount = amount;
		this.appliedAt = appliedAt;
	}
}
