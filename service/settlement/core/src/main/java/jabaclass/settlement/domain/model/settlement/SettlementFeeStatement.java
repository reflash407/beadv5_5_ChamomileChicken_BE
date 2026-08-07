package jabaclass.settlement.domain.model.settlement;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.UUID;

import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;

@Getter
@Entity
@Table(name = "settlement_fee_statements")
@IdClass(SettlementFeeStatement.Key.class)
public class SettlementFeeStatement {

	public record Key(UUID settlementId, long rateMicros) implements Serializable {
	}

	@Id
	@Column(name = "settlement_id")
	private UUID settlementId;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "settlement_id", insertable = false, updatable = false)
	@OnDelete(action = OnDeleteAction.CASCADE)
	private Settlement settlement;

	@Id
	private long rateMicros;

	@Column(nullable = false, precision = 19, scale = 2)
	private BigDecimal baseAmount;

	@Column(nullable = false, precision = 19, scale = 2)
	private BigDecimal feeAmount;

	@Column(nullable = false)
	private long transactionCount;
}
