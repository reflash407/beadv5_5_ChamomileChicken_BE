package jabaclass.settlement.infrastructure.batch.launcher;

import java.time.Instant;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.UUID;

import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.InvalidJobParametersException;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.launch.JobRestartException;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.ErrorCode;
import jabaclass.settlement.application.dto.calculation.SettlementCalculationRunPlan;
import jabaclass.settlement.application.dto.calculation.SettlementCalculationRunPlan.Kind;
import jabaclass.settlement.application.exception.SettlementBatchErrorCode;
import jabaclass.settlement.application.service.calculation.SettlementCalculationRunService;
import jabaclass.settlement.infrastructure.batch.config.SettlementTimeBasedCalculationJobConfig;
import jabaclass.settlement.infrastructure.batch.config.SettlementRedisAggregationJobConfig;
import jabaclass.settlement.infrastructure.batch.config.PayoutJobConfig;
import jabaclass.settlement.infrastructure.batch.lock.SettlementBatchLockManager;
import jabaclass.settlement.infrastructure.batch.lock.SettlementCalculationRunLock;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationWindow;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class SettlementBatchJobLauncher {

	public static final String LOCK_KEY_PARAMETER_NAME = "settlementBatchLockKey";
	public static final String SETTLEMENT_MONTH_PARAMETER_NAME = "settlementMonth";
	public static final String RUN_ID_PARAMETER_NAME = "runId";
	private static final String REQUESTED_AT_PARAMETER_NAME = "requestedAt";
	private static final String AGGREGATION_JOB = "settlementAggregationJob";

	private final JobOperator jobOperator;
	private final JobRepository jobRepository;
	private final Map<String, Job> jobs;
	private final SettlementBatchLockManager settlementBatchLockManager;
	private final SettlementCalculationRunLock calculationRunLock;
	private final SettlementCalculationRunService calculationRuns;

	@Value("${settlement.batch.calculate.job-name:" + SettlementTimeBasedCalculationJobConfig.DAILY_JOB + "}")
	private String calculationJobName;

	public JobExecution startRequestedJob(String jobName, String month, UUID runId) {
		return startRequestedJob(jobName, month, runId, null, null);
	}

	public JobExecution startRequestedJob(
		String jobName,
		String month,
		UUID runId,
		String businessDate,
		String inputCutoffAt
	) {
		return startRequestedJob(jobName, month, runId, new Options(businessDate, inputCutoffAt, null, null, null));
	}

	public JobExecution startRequestedJob(String jobName, String month, UUID runId, Options options) {
		String settlementMonth;
		try {
			String normalizedMonth = month.matches("\\d{2}-\\d{2}") ? "20" + month : month;
			settlementMonth = YearMonth.parse(normalizedMonth).toString();
		} catch (DateTimeParseException e) {
			throw new BusinessException(SettlementBatchErrorCode.SETTLEMENT_BATCH_PARAMETER_INVALID, e);
		}

		RequestedJob requested = switch (jobName) {
			case "calculate" -> new RequestedJob(
				calculationJobName, SettlementBatchErrorCode.SETTLEMENT_CALCULATE_FAILED, true,
				SettlementTimeBasedCalculationJobConfig.DAILY_JOB.equals(calculationJobName) ? Kind.DAILY : null);
			case "recalculate" -> new RequestedJob(SettlementTimeBasedCalculationJobConfig.RECALCULATE_JOB,
				SettlementBatchErrorCode.SETTLEMENT_CALCULATE_FAILED, true, Kind.RECALCULATE);
			case "adjust" -> new RequestedJob(SettlementTimeBasedCalculationJobConfig.ADJUSTMENT_JOB,
				SettlementBatchErrorCode.SETTLEMENT_CALCULATE_FAILED, true, Kind.ADJUSTMENT);
			case "aggregate" -> new RequestedJob(
				AGGREGATION_JOB, SettlementBatchErrorCode.SETTLEMENT_AGGREGATE_FAILED);
			case "aggregate-redis" -> new RequestedJob(
				SettlementRedisAggregationJobConfig.JOB_NAME, SettlementBatchErrorCode.SETTLEMENT_AGGREGATE_FAILED);
			case "transfer" -> new RequestedJob(
				PayoutJobConfig.DISPATCH_JOB, SettlementBatchErrorCode.SETTLEMENT_TRANSFER_FAILED);
			case "transfer-parallel" -> new RequestedJob(
				PayoutJobConfig.PARALLEL_DISPATCH_JOB, SettlementBatchErrorCode.SETTLEMENT_TRANSFER_FAILED);
			case "transfer-reconcile" -> new RequestedJob(
				PayoutJobConfig.RECOVERY_JOB, SettlementBatchErrorCode.SETTLEMENT_TRANSFER_FAILED);
			case "transfer-audit" -> new RequestedJob(
				PayoutJobConfig.AUDIT_JOB, SettlementBatchErrorCode.SETTLEMENT_TRANSFER_FAILED);
			default -> throw new BusinessException(SettlementBatchErrorCode.SETTLEMENT_BATCH_PARAMETER_INVALID);
		};
		if (requested.isCalculation()) {
			return calculationRunLock.runExclusive(() -> start(
				requested, settlementMonth, runId, options
			));
		}
		return start(requested, settlementMonth, runId, options);
	}

	private JobExecution start(
		RequestedJob requested,
		String settlementMonth,
		UUID runId,
		Options options
	) {
		String jobName = requested.name();
		Job job = jobs.get(jobName);
		if (job == null) {
			throw new BusinessException(SettlementBatchErrorCode.SETTLEMENT_BATCH_PARAMETER_INVALID);
		}
		boolean reconcileOnly = PayoutJobConfig.RECOVERY_JOB.equals(jobName);
		String lockKey = reconcileOnly ? null : settlementBatchLockManager.createMonthlyLockKey(settlementMonth);
		boolean acquired = false;
		boolean handedOff = false;

		try {
			acquired = !reconcileOnly && settlementBatchLockManager.acquire(lockKey, job.getName(), settlementMonth);
			if (!reconcileOnly && !acquired) {
				throw new BusinessException(
					SettlementBatchErrorCode.SETTLEMENT_BATCH_ALREADY_RUNNING);
			}

			if (requested.kind() == null && !reconcileOnly) {
				calculationRuns.requireCompletedRuns(settlementMonth);
			}
			Instant requestedAt = Instant.now();
			JobParametersBuilder parameterBuilder =
				new JobParametersBuilder()
					.addString(SETTLEMENT_MONTH_PARAMETER_NAME, settlementMonth)
					.addString(RUN_ID_PARAMETER_NAME, runId.toString())
					.addLong(REQUESTED_AT_PARAMETER_NAME, requestedAt.toEpochMilli(), !requested.isCalculation());
			if (acquired) {
				parameterBuilder.addString(LOCK_KEY_PARAMETER_NAME, lockKey, false);
			}
			if (requested.kind() != null) {
				SettlementCalculationRunPlan plan = calculationRuns.begin(SettlementCalculationRunParameters.toRequest(
					requested.kind(), settlementMonth, runId, options, requestedAt));
				parameterBuilder
					.addString("attemptId", UUID.randomUUID().toString())
					.addString(SettlementCalculationWindow.BUSINESS_DATE_PARAMETER, plan.businessDate().toString(), false)
					.addString(SettlementCalculationWindow.INPUT_CUTOFF_PARAMETER, plan.inputCutoffAt().toString(), false);
			} else if (requested.isCalculation()) {
				JobExecution previous = jobRepository.getLastJobExecution(jobName, parameterBuilder.toJobParameters());
				if (previous != null) {
					SettlementCalculationRunParameters.requireOriginalWindow(previous.getJobParameters(), options);
					if (previous.getStatus() == BatchStatus.COMPLETED) {
						return previous;
					}
					JobExecution restarted = jobOperator.restart(previous);
					handedOff = true;
					return restarted;
				}
				SettlementCalculationWindow window = SettlementCalculationWindow.resolve(
					settlementMonth, options.businessDate(), options.inputCutoffAt(), requestedAt
				);
				parameterBuilder
					.addString(SettlementCalculationWindow.BUSINESS_DATE_PARAMETER, window.businessDate().toString(), false)
					.addString(SettlementCalculationWindow.INPUT_CUTOFF_PARAMETER, window.inputCutoffAt().toString(), false);
			}

			JobParameters jobParameters = parameterBuilder.toJobParameters();
			JobExecution execution = jobOperator.start(job, jobParameters);
			handedOff = true;
			return execution;
		} catch (BusinessException e) {
			throw e;
		} catch (JobExecutionAlreadyRunningException | JobRestartException | JobInstanceAlreadyCompleteException e) {
			throw new BusinessException(SettlementBatchErrorCode.SETTLEMENT_BATCH_ALREADY_RUNNING, e);
		} catch (InvalidJobParametersException | IllegalArgumentException | DateTimeParseException e) {
			throw new BusinessException(SettlementBatchErrorCode.SETTLEMENT_BATCH_PARAMETER_INVALID, e);
		} catch (Exception e) {
			throw new BusinessException(requested.failureErrorCode(), e);
		} finally {
			if (acquired && !handedOff) {
				settlementBatchLockManager.release(lockKey);
			}
		}
	}

	public record Options(String businessDate, String inputCutoffAt, String createdFrom, String sourceRunId, String reason) {
	}

	private record RequestedJob(String name, ErrorCode failureErrorCode, boolean isCalculation, Kind kind) {

		RequestedJob(String name, ErrorCode failureErrorCode) {
			this(name, failureErrorCode, false, null);
		}
	}
}
