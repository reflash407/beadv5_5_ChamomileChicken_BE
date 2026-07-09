package jabaclass.settlement.infrastructure.batch.partition;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.UUID;

public record SettlementCalculationRange(Boundary startInclusive, Boundary endExclusive) implements Serializable {

	public static final String CONTEXT_KEY = "settlementCalculationRange";
	public static final SettlementCalculationRange UNBOUNDED = new SettlementCalculationRange(null, null);

	public record Boundary(LocalDateTime occurredAt, UUID id) implements Serializable {
	}
}
