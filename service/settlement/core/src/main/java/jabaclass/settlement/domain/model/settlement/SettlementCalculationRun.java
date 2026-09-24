package jabaclass.settlement.domain.model.settlement;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** 영속화한 계산 범위와 완료 여부. 사용자 실행 ID는 재실행해도 같다. */
@Entity
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "settlement_calculation_runs", indexes = {
	@Index(name = "idx_calculation_runs_window", columnList = "kind, completed, input_cutoff_at"),
	@Index(name = "idx_calculation_runs_month", columnList = "settlement_month, completed")
})
public class SettlementCalculationRun {

	@Id
	private UUID id;
	@Column(nullable = false, length = 16)
	private String kind;
	@Column(nullable = false, length = 7)
	private String settlementMonth;
	@Column(nullable = false)
	private LocalDate businessDate;
	@Column(nullable = false)
	private Instant inputFromAt;
	@Column(nullable = false)
	private Instant inputCutoffAt;
	private LocalDate previousBusinessDate;
	private UUID sourceRunId;
	@Column(length = 500)
	private String reason;
	@Column(nullable = false)
	private boolean completed;
}
