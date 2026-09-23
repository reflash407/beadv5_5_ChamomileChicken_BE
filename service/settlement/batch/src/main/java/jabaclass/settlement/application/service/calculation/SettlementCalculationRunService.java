package jabaclass.settlement.application.service.calculation;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.application.dto.calculation.SettlementCalculationRunPlan;
import jabaclass.settlement.application.dto.calculation.SettlementCalculationRunPlan.Kind;
import jabaclass.settlement.application.exception.SettlementBatchErrorCode;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationWindow;
import jabaclass.settlement.domain.repository.SettlementAdjustmentRepository;
import jabaclass.settlement.domain.repository.SettlementCalculationRunRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SettlementCalculationRunService {

	private final SettlementCalculationRunRepository runs;
	private final SettlementAdjustmentRepository adjustments;
	@Value("${settlement.batch.calculate.ingestion-overlap-seconds:300}")
	private long ingestionOverlapSeconds;

	@Transactional
	public SettlementCalculationRunPlan begin(Request request) {
		Optional<SettlementCalculationRunPlan> existing = runs.find(request.id());
		if (existing.isPresent()) {
			SettlementCalculationRunPlan plan = existing.get();
			requireSameRequest(plan, request);
			return plan;
		}

		if (runs.hasUnfinished(request.month(), request.id(), request.kind() != Kind.ADJUSTMENT)) {
			throw rejected("완료되지 않은 정산 계산이 있습니다. 기존 실행 ID로 이어서 실행해야 합니다.");
		}
		if (request.kind() != Kind.DAILY && request.reason() == null) {
			throw rejected("계산을 변경하는 사유를 지정해야 합니다.");
		}

		SettlementCalculationRunPlan plan = switch (request.kind()) {
			case DAILY -> daily(request);
			case RECALCULATE -> recalculate(request);
			case ADJUSTMENT -> adjustment(request);
		};
		runs.insert(plan);
		return plan;
	}

	public void requireCompletedRuns(String month) {
		if (runs.hasUnfinished(month)) {
			throw rejected("완료되지 않은 계산 실행이 있습니다. 해당 실행을 먼저 재개해야 합니다.");
		}
	}

	public SettlementCalculationRunPlan plan(UUID id) {
		return runs.find(id).orElseThrow(() -> rejected("정산 계산 실행을 찾을 수 없습니다."));
	}

	@Transactional
	public void complete(UUID id) {
		runs.complete(id);
	}

	private SettlementCalculationRunPlan daily(Request request) {
		requireOpenCalculationMonth(request.month());
		SettlementCalculationWindow window = request.window();
		Optional<SettlementCalculationRunPlan> previous = runs.latestDaily();
		Instant lastCutoff = previous.map(SettlementCalculationRunPlan::inputCutoffAt).orElse(Instant.EPOCH);
		LocalDate previousDate = previous.map(SettlementCalculationRunPlan::businessDate).orElse(null);
		if (window.inputCutoffAt().isBefore(lastCutoff)
			|| (previousDate != null && window.businessDate().isBefore(previousDate))) {
			throw rejected("일배치의 적재 마감과 처리 기준일은 이전 완료 구간보다 앞설 수 없습니다.");
		}
		if (ingestionOverlapSeconds < 0) {
			throw new IllegalArgumentException("적재 구간 중첩 시간은 0 이상이어야 합니다.");
		}
		// The overlap lets the next run see recently committed arrivals whose created_at precedes the last cutoff.
		Instant from = previous.isPresent() ? lastCutoff.minusSeconds(ingestionOverlapSeconds) : lastCutoff;
		return new SettlementCalculationRunPlan(request.id(), Kind.DAILY, request.month(), window.businessDate(),
			from, window.inputCutoffAt(), previousDate, null, null, false);
	}

	private SettlementCalculationRunPlan recalculate(Request request) {
		requireOpenCalculationMonth(request.month());
		SettlementCalculationRunPlan source = runs.latestDaily()
			.filter(plan -> plan.id().equals(request.sourceRunId()) && plan.month().equals(request.month()))
			.orElseThrow(() -> rejected("같은 정산월의 가장 최근 완료된 일배치만 재계산할 수 있습니다."));
		if ((request.businessDateProvided() && !request.window().businessDate().equals(source.businessDate()))
			|| (request.cutoffProvided() && !request.window().inputCutoffAt().equals(source.inputCutoffAt()))) {
			throw rejected("재계산은 원본 실행의 처리 기준일과 적재 마감을 사용합니다.");
		}
		if (runs.hasOutsideRefund(source.id())) {
			throw rejected("이 실행의 원결제를 참조하는 다른 실행의 환불 계산이 있습니다.");
		}

		runs.resetResults(source.id());
		return new SettlementCalculationRunPlan(request.id(), Kind.RECALCULATE, request.month(), source.businessDate(),
			source.inputFromAt(), source.inputCutoffAt(), source.previousBusinessDate(), source.id(), request.reason(),
			false);
	}

	private SettlementCalculationRunPlan adjustment(Request request) {
		if (runs.hasSettlementsWithPreparationState(request.month(), true)) {
			throw rejected("Job 2 집계를 완료한 뒤 누락분을 반영할 수 있습니다.");
		}
		SettlementCalculationWindow window = request.window();
		if (request.inputFromAt() == null || !request.cutoffProvided()
			|| !request.inputFromAt().isBefore(window.inputCutoffAt())) {
			throw rejected("누락분 적재 시작 시각과 종료 시각을 지정해야 합니다.");
		}
		LocalDateTime from = LocalDateTime.ofInstant(request.inputFromAt(), ZoneId.systemDefault());
		if (adjustments.hasUnavailableCandidates(request.month(), from, window.createdBefore(), window.occurredBefore())) {
			throw rejected("선택한 적재 구간에 송금 시도 또는 상계가 시작된 정산의 누락분이 있습니다.");
		}
		return new SettlementCalculationRunPlan(request.id(), Kind.ADJUSTMENT, request.month(), window.businessDate(),
			request.inputFromAt(), window.inputCutoffAt(), null, null, request.reason(), false);
	}

	private void requireOpenCalculationMonth(String month) {
		if (runs.hasSettlementsWithPreparationState(month, false)) {
			throw rejected("금액이 확정된 월 정산은 누락분 반영 또는 별도의 정정 절차를 사용해야 합니다.");
		}
	}

	private void requireSameRequest(SettlementCalculationRunPlan saved, Request request) {
		if (saved.kind() != request.kind() || !saved.month().equals(request.month())
			|| (request.sourceRunId() != null && !request.sourceRunId().equals(saved.sourceRunId()))
			|| (request.inputFromAt() != null && !request.inputFromAt().equals(saved.inputFromAt()))
			|| (request.businessDateProvided() && !request.window().businessDate().equals(saved.businessDate()))
			|| (request.cutoffProvided() && !request.window().inputCutoffAt().equals(saved.inputCutoffAt()))
			|| (request.reason() != null && !request.reason().equals(saved.reason()))) {
			throw rejected("같은 실행 ID의 정산월, 구간, 원본 실행, 사유는 변경할 수 없습니다.");
		}
	}

	private BusinessException rejected(String detail) {
		return new BusinessException(SettlementBatchErrorCode.SETTLEMENT_CALCULATION_CHANGE_REJECTED, detail);
	}

	public record Request(
		UUID id,
		Kind kind,
		String month,
		SettlementCalculationWindow window,
		boolean businessDateProvided,
		boolean cutoffProvided,
		Instant inputFromAt,
		UUID sourceRunId,
		String reason
	) {
	}
}
