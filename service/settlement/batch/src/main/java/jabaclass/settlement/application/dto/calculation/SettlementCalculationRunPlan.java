package jabaclass.settlement.application.dto.calculation;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record SettlementCalculationRunPlan(
	UUID id,
	Kind kind,
	String month,
	LocalDate businessDate,
	Instant inputFromAt,
	Instant inputCutoffAt,
	LocalDate previousBusinessDate,
	UUID sourceRunId,
	String reason,
	boolean completed
) {

	public enum Kind {
		DAILY, RECALCULATE, ADJUSTMENT
	}

	public UUID resultRunId() {
		return sourceRunId == null ? id : sourceRunId;
	}
}
