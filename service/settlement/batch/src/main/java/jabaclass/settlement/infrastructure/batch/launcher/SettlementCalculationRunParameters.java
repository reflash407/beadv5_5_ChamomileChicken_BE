package jabaclass.settlement.infrastructure.batch.launcher;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.batch.core.job.parameters.JobParameters;

import jabaclass.settlement.application.dto.calculation.SettlementCalculationRunPlan.Kind;
import jabaclass.settlement.application.exception.SettlementBatchErrorCode;
import jabaclass.settlement.application.service.calculation.SettlementCalculationRunService.Request;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchJobLauncher.Options;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationWindow;

final class SettlementCalculationRunParameters {

	private SettlementCalculationRunParameters() {
	}

	static Request toRequest(Kind kind, String month, UUID runId, Options options, Instant requestedAt) {
		SettlementCalculationWindow window = SettlementCalculationWindow.resolve(
			month, options.businessDate(), options.inputCutoffAt(), requestedAt);
		Instant from = present(options.createdFrom()) ? OffsetDateTime.parse(options.createdFrom()).toInstant() : null;
		UUID source = present(options.sourceRunId()) ? UUID.fromString(options.sourceRunId()) : null;
		String reason = present(options.reason()) ? options.reason().strip() : null;
		if (reason != null && reason.length() > 500) {
			throw new BusinessException(
				SettlementBatchErrorCode.SETTLEMENT_BATCH_PARAMETER_INVALID, "사유는 500자 이하여야 합니다.");
		}

		return new Request(runId, kind, month, window, present(options.businessDate()),
			present(options.inputCutoffAt()), from, source, reason);
	}

	static void requireOriginalWindow(JobParameters original, Options options) {
		String businessDate = options.businessDate();
		String inputCutoffAt = options.inputCutoffAt();
		boolean dateChanged = present(businessDate)
			&& !businessDate.equals(original.getString(SettlementCalculationWindow.BUSINESS_DATE_PARAMETER));
		boolean cutoffChanged = present(inputCutoffAt)
			&& !OffsetDateTime.parse(inputCutoffAt).toInstant().toString()
				.equals(original.getString(SettlementCalculationWindow.INPUT_CUTOFF_PARAMETER));
		if (dateChanged || cutoffChanged) {
			throw new BusinessException(
				SettlementBatchErrorCode.SETTLEMENT_BATCH_PARAMETER_INVALID,
				"같은 run-id의 처리 기준일과 적재 마감은 변경할 수 없습니다."
			);
		}
	}

	private static boolean present(String value) {
		return value != null && !value.isBlank();
	}
}
