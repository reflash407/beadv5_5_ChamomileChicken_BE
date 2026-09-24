package jabaclass.settlement.infrastructure.batch.config;

import static jabaclass.settlement.infrastructure.batch.config.SettlementCalculateJobConfig.CHUNK_SIZE;
import static jabaclass.settlement.domain.model.settlement.SettlementTargetType.PAYMENT;
import static jabaclass.settlement.domain.model.settlement.SettlementTargetType.REFUND;

import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.flow.FlowExecutionStatus;
import org.springframework.batch.core.job.flow.JobExecutionDecider;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.PlatformTransactionManager;

import jabaclass.settlement.application.dto.calculation.SettlementCalculationRunPlan;
import jabaclass.settlement.application.service.calculation.SettlementAdjustmentService;
import jabaclass.settlement.application.service.calculation.SettlementCalculationChunk;
import jabaclass.settlement.application.service.calculation.SettlementCalculationRunService;
import jabaclass.settlement.domain.repository.SettlementCalculationRepository;
import jabaclass.settlement.infrastructure.batch.listener.SettlementBatchTimingListener;
import jabaclass.settlement.infrastructure.batch.listener.SettlementJobExecutionListener;
import jabaclass.settlement.infrastructure.batch.reader.SettlementTimeWindowReaders;
import jabaclass.settlement.infrastructure.batch.reader.SettlementTimeWindowReaders.Candidate;
import jabaclass.settlement.infrastructure.batch.writer.SettlementTimeWindowCalculationWriter;

@Configuration
@Profile("!benchmark-job1")
public class SettlementTimeBasedCalculationJobConfig {

	public static final String DAILY_JOB = "settlementTimeBasedCalculateJob";
	public static final String RECALCULATE_JOB = "settlementRecalculateJob";
	public static final String ADJUSTMENT_JOB = "settlementAdjustmentJob";

	private static final String RUN_ID = "runId";
	private static final String RUN_ID_EXPRESSION = "#{jobParameters['runId']}";
	private static final String RUN = "RUN";
	private static final String ALREADY_COMPLETED = "ALREADY_COMPLETED";

	@Bean
	public Job settlementTimeBasedCalculateJob(
		JobRepository repository,
		SettlementJobExecutionListener listener,
		SettlementCalculationRunService runs,
		@Qualifier("timeBasedSellerPreparationStep") Step preparation,
		@Qualifier("legacySettlementCalculationStep") Step legacy,
		@Qualifier("timeBasedPaymentStep") Step payment,
		@Qualifier("timeBasedRefundStep") Step refund,
		@Qualifier("completeCalculationRunStep") Step complete
	) {
		return dailyJob(DAILY_JOB, repository, listener, runs, preparation, legacy, payment, refund, complete);
	}

	@Bean
	public Job settlementRecalculateJob(
		JobRepository repository,
		SettlementJobExecutionListener listener,
		SettlementCalculationRunService runs,
		@Qualifier("timeBasedSellerPreparationStep") Step preparation,
		@Qualifier("timeBasedPaymentStep") Step payment,
		@Qualifier("timeBasedRefundStep") Step refund,
		@Qualifier("completeCalculationRunStep") Step complete
	) {
		JobExecutionDecider pendingRun = pendingRun(runs);
		return new JobBuilder(RECALCULATE_JOB, repository).listener(listener)
			.start(pendingRun).on(ALREADY_COMPLETED).end()
			.from(pendingRun).on(RUN).to(preparation).next(payment).next(refund).next(complete)
			.end().build();
	}

	@Bean
	public Job settlementAdjustmentJob(
		JobRepository repository,
		SettlementJobExecutionListener listener,
		SettlementCalculationRunService runs,
		@Qualifier("adjustmentPaymentStep") Step payment,
		@Qualifier("adjustmentRefundStep") Step refund,
		@Qualifier("completeCalculationRunStep") Step complete
	) {
		JobExecutionDecider pendingRun = pendingRun(runs);
		return new JobBuilder(ADJUSTMENT_JOB, repository).listener(listener)
			.start(pendingRun).on(ALREADY_COMPLETED).end()
			.from(pendingRun).on(RUN).to(payment).next(refund).next(complete)
			.end().build();
	}

	private Job dailyJob(
		String name,
		JobRepository repository,
		SettlementJobExecutionListener listener,
		SettlementCalculationRunService runs,
		Step preparation,
		Step legacy,
		Step payment,
		Step refund,
		Step complete
	) {
		JobExecutionDecider pendingRun = pendingRun(runs);
		return new JobBuilder(name, repository).listener(listener)
			.listener(SettlementCalculateJobConfig.windowListener())
			.start(pendingRun).on(ALREADY_COMPLETED).end()
			.from(pendingRun).on(RUN).to(preparation).next(legacy).next(payment).next(refund).next(complete)
			.end().build();
	}

	private JobExecutionDecider pendingRun(SettlementCalculationRunService runs) {
		return (job, step) -> {
			UUID id = UUID.fromString(job.getJobParameters().getString(RUN_ID));
			return new FlowExecutionStatus(runs.plan(id).completed() ? ALREADY_COMPLETED : RUN);
		};
	}

	@Bean
	public Step completeCalculationRunStep(
		JobRepository repository,
		PlatformTransactionManager tx,
		SettlementCalculationRunService runs
	) {
		return new StepBuilder("completeCalculationRunStep", repository).tasklet((contribution, context) -> {
			UUID id = UUID.fromString(contribution.getStepExecution().getJobParameters().getString(RUN_ID));
			runs.complete(id);
			return RepeatStatus.FINISHED;
		}, tx).build();
	}

	@Bean
	@StepScope
	public SettlementTimeWindowReaders timeBasedReaders(
		DataSource source,
		SettlementCalculationRunService runs,
		@Value(RUN_ID_EXPRESSION) String id,
		@Value(CHUNK_SIZE) int size
	) {
		return new SettlementTimeWindowReaders(source, runs.plan(UUID.fromString(id)), size);
	}

	@Bean
	@StepScope
	public ItemStreamReader<UUID> timeBasedSellerReader(SettlementTimeWindowReaders readers) {
		return readers.preparation();
	}

	@Bean
	@StepScope
	public ItemStreamReader<Candidate> timeBasedPaymentReader(SettlementTimeWindowReaders readers) {
		return readers.calculation(PAYMENT);
	}

	@Bean
	@StepScope
	public ItemStreamReader<Candidate> timeBasedRefundReader(SettlementTimeWindowReaders readers) {
		return readers.calculation(REFUND);
	}

	@Bean
	@StepScope
	public ItemStreamReader<Candidate> adjustmentPaymentReader(SettlementTimeWindowReaders readers) {
		return readers.adjustment(PAYMENT);
	}

	@Bean
	@StepScope
	public ItemStreamReader<Candidate> adjustmentRefundReader(SettlementTimeWindowReaders readers) {
		return readers.adjustment(REFUND);
	}

	@Bean
	@StepScope
	public SettlementTimeWindowCalculationWriter timeBasedWriter(
		SettlementCalculationRunService runs,
		SettlementCalculationChunk calculation,
		SettlementCalculationRepository repository,
		@Value(RUN_ID_EXPRESSION) String id
	) {
		SettlementCalculationRunPlan plan = runs.plan(UUID.fromString(id));
		return new SettlementTimeWindowCalculationWriter(repository, inputs -> {
			SettlementCalculationChunk.Result result = calculation.calculate(plan.month(), inputs);
			repository.insertCalculations(result.calculations(), plan.resultRunId());
			return result;
		}, plan.resultRunId());
	}

	@Bean
	@StepScope
	public SettlementTimeWindowCalculationWriter adjustmentWriter(
		SettlementCalculationRunService runs,
		SettlementAdjustmentService adjustment,
		SettlementCalculationRepository repository,
		@Value(RUN_ID_EXPRESSION) String id
	) {
		SettlementCalculationRunPlan plan = runs.plan(UUID.fromString(id));
		return new SettlementTimeWindowCalculationWriter(repository, inputs -> adjustment.calculateAndApply(plan, inputs),
			plan.id());
	}

	@Bean
	public Step timeBasedSellerPreparationStep(
		JobRepository repository,
		PlatformTransactionManager tx,
		@Qualifier("timeBasedSellerReader") ItemStreamReader<UUID> reader,
		@Qualifier("settlementPreparationWriter") ItemWriter<UUID> writer,
		SettlementBatchTimingListener timing,
		@Value(CHUNK_SIZE) int size
	) {
		return SettlementCalculateJobConfig.preparationStep(repository, tx, reader, writer, timing, size);
	}

	@Bean
	public Step timeBasedPaymentStep(
		JobRepository repository, PlatformTransactionManager tx,
		@Qualifier("timeBasedPaymentReader") ItemStreamReader<Candidate> reader,
		@Qualifier("timeBasedWriter") SettlementTimeWindowCalculationWriter writer,
		SettlementBatchTimingListener timing, @Value(CHUNK_SIZE) int size
	) {
		return SettlementCalculateJobConfig.calculationStep(
			"settlementPaymentTargetCalculationStep", repository, tx, reader, writer, timing, size);
	}

	@Bean
	public Step timeBasedRefundStep(
		JobRepository repository, PlatformTransactionManager tx,
		@Qualifier("timeBasedRefundReader") ItemStreamReader<Candidate> reader,
		@Qualifier("timeBasedWriter") SettlementTimeWindowCalculationWriter writer,
		SettlementBatchTimingListener timing, @Value(CHUNK_SIZE) int size
	) {
		return SettlementCalculateJobConfig.calculationStep(
			"settlementRefundTargetCalculationStep", repository, tx, reader, writer, timing, size);
	}

	@Bean
	public Step adjustmentPaymentStep(
		JobRepository repository, PlatformTransactionManager tx,
		@Qualifier("adjustmentPaymentReader") ItemStreamReader<Candidate> reader,
		@Qualifier("adjustmentWriter") SettlementTimeWindowCalculationWriter writer,
		SettlementBatchTimingListener timing, @Value(CHUNK_SIZE) int size
	) {
		return SettlementCalculateJobConfig.calculationStep(
			"settlementAdjustmentPaymentStep", repository, tx, reader, writer, timing, size);
	}

	@Bean
	public Step adjustmentRefundStep(
		JobRepository repository, PlatformTransactionManager tx,
		@Qualifier("adjustmentRefundReader") ItemStreamReader<Candidate> reader,
		@Qualifier("adjustmentWriter") SettlementTimeWindowCalculationWriter writer,
		SettlementBatchTimingListener timing, @Value(CHUNK_SIZE) int size
	) {
		return SettlementCalculateJobConfig.calculationStep(
			"settlementAdjustmentRefundStep", repository, tx, reader, writer, timing, size);
	}
}
