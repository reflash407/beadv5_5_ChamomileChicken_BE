package jabaclass.settlement.infrastructure.batch.config;

import static jabaclass.settlement.infrastructure.batch.config.SettlementCalculateJobConfig.BUSINESS_DATE_EXPRESSION;
import static jabaclass.settlement.infrastructure.batch.config.SettlementCalculateJobConfig.CHUNK_SIZE;
import static jabaclass.settlement.infrastructure.batch.config.SettlementCalculateJobConfig.INPUT_CUTOFF_EXPRESSION;
import static jabaclass.settlement.infrastructure.batch.config.SettlementCalculateJobConfig.window;

import javax.sql.DataSource;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;

import jabaclass.settlement.application.dto.calculation.SettlementCalculationInput;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.infrastructure.batch.listener.SettlementBatchTimingListener;
import jabaclass.settlement.infrastructure.batch.listener.SettlementJobExecutionListener;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationPartitionPlanner;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationPartitioner;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationRange;
import jabaclass.settlement.infrastructure.batch.partition.SettlementExactCalculationPartitionPlanner;
import jabaclass.settlement.infrastructure.batch.reader.SettlementTargetCalculationItemReader;
import jabaclass.settlement.infrastructure.batch.writer.SettlementCalculationWriter;
import jabaclass.settlement.infrastructure.persistence.SettlementCalculationPartitionRepository;

@Configuration
@Profile("calculation-partitioned")
public class SettlementPartitionedCalculateJobConfig {

	public static final String JOB_NAME = "settlementPartitionedCalculateJob";
	private static final String MONTH = "#{jobParameters['settlementMonth']}";
	private static final String RANGE = "#{stepExecutionContext['" + SettlementCalculationRange.CONTEXT_KEY + "']}";
	private static final String ROWS_PER_PARTITION = "${settlement.batch.calculate.rows-per-partition:1000000}";
	private static final String WORKERS = "${settlement.batch.calculate.workers:2}";

	@Bean
	public Job settlementPartitionedCalculateJob(
		JobRepository repository,
		Step settlementMonthlyPreparationStep,
		Step legacySettlementCalculationStep,
		Step settlementPaymentCalculationManagerStep,
		Step settlementRefundCalculationManagerStep,
		SettlementJobExecutionListener listener
	) {
		return SettlementCalculateJobConfig.buildJob(JOB_NAME, repository, settlementMonthlyPreparationStep,
			legacySettlementCalculationStep, settlementPaymentCalculationManagerStep,
			settlementRefundCalculationManagerStep, listener);
	}

	@Bean
	public SettlementCalculationPartitionPlanner settlementExactCalculationPartitionPlanner(
		SettlementCalculationPartitionRepository candidates
	) {
		return new SettlementExactCalculationPartitionPlanner(candidates);
	}

	@Bean
	public ThreadPoolTaskExecutor settlementCalculationExecutor(@Value(WORKERS) int workers) {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setCorePoolSize(workers);
		executor.setMaxPoolSize(workers);
		executor.setThreadNamePrefix("settlement-calculate-");
		return executor;
	}

	@Bean
	public Step settlementPaymentCalculationManagerStep(
		JobRepository repository,
		@Qualifier("settlementPaymentCalculationWorkerStep") Step worker,
		@Qualifier("settlementPaymentCalculationPartitioner") SettlementCalculationPartitioner partitioner,
		@Qualifier("settlementCalculationExecutor") ThreadPoolTaskExecutor executor
	) {
		return managerStep("settlementPaymentCalculationManagerStep", repository, worker, partitioner, executor);
	}

	@Bean
	public Step settlementRefundCalculationManagerStep(
		JobRepository repository,
		@Qualifier("settlementRefundCalculationWorkerStep") Step worker,
		@Qualifier("settlementRefundCalculationPartitioner") SettlementCalculationPartitioner partitioner,
		@Qualifier("settlementCalculationExecutor") ThreadPoolTaskExecutor executor
	) {
		return managerStep("settlementRefundCalculationManagerStep", repository, worker, partitioner, executor);
	}

	private Step managerStep(
		String name,
		JobRepository repository,
		Step worker,
		SettlementCalculationPartitioner partitioner,
		ThreadPoolTaskExecutor executor
	) {
		return new StepBuilder(name, repository)
			.partitioner(worker.getName(), partitioner)
			.step(worker)
			.gridSize(executor.getCorePoolSize())
			.taskExecutor(executor)
			.build();
	}

	@Bean
	@StepScope
	public SettlementCalculationPartitioner settlementPaymentCalculationPartitioner(
		SettlementCalculationPartitionPlanner planner,
		JobRepository repository,
		PlatformTransactionManager tx,
		@Value("#{stepExecution}") StepExecution execution,
		@Value(MONTH) String month,
		@Value(BUSINESS_DATE_EXPRESSION) String businessDate,
		@Value(INPUT_CUTOFF_EXPRESSION) String inputCutoffAt,
		@Value(ROWS_PER_PARTITION) long rowsPerPartition
	) {
		return new SettlementCalculationPartitioner(planner, repository, tx, execution,
			window(month, businessDate, inputCutoffAt), SettlementTargetType.PAYMENT, rowsPerPartition);
	}

	@Bean
	@StepScope
	public SettlementCalculationPartitioner settlementRefundCalculationPartitioner(
		SettlementCalculationPartitionPlanner planner,
		JobRepository repository,
		PlatformTransactionManager tx,
		@Value("#{stepExecution}") StepExecution execution,
		@Value(MONTH) String month,
		@Value(BUSINESS_DATE_EXPRESSION) String businessDate,
		@Value(INPUT_CUTOFF_EXPRESSION) String inputCutoffAt,
		@Value(ROWS_PER_PARTITION) long rowsPerPartition
	) {
		return new SettlementCalculationPartitioner(planner, repository, tx, execution,
			window(month, businessDate, inputCutoffAt), SettlementTargetType.REFUND, rowsPerPartition);
	}

	@Bean
	public Step settlementPaymentCalculationWorkerStep(
		JobRepository repository,
		PlatformTransactionManager tx,
		@Qualifier("settlementPaymentPartitionReader") ItemStreamReader<SettlementCalculationInput> reader,
		SettlementCalculationWriter writer,
		SettlementBatchTimingListener timing,
		@Value(CHUNK_SIZE) int size
	) {
		return SettlementCalculateJobConfig.calculationStep(
			"settlementPaymentCalculationWorkerStep", repository, tx, reader, writer, timing, size);
	}

	@Bean
	public Step settlementRefundCalculationWorkerStep(
		JobRepository repository,
		PlatformTransactionManager tx,
		@Qualifier("settlementRefundPartitionReader") ItemStreamReader<SettlementCalculationInput> reader,
		SettlementCalculationWriter writer,
		SettlementBatchTimingListener timing,
		@Value(CHUNK_SIZE) int size
	) {
		return SettlementCalculateJobConfig.calculationStep(
			"settlementRefundCalculationWorkerStep", repository, tx, reader, writer, timing, size);
	}

	@Bean
	@StepScope
	public ItemStreamReader<SettlementCalculationInput> settlementPaymentPartitionReader(
		DataSource source,
		@Value(MONTH) String month,
		@Value(BUSINESS_DATE_EXPRESSION) String businessDate,
		@Value(INPUT_CUTOFF_EXPRESSION) String inputCutoffAt,
		@Value(RANGE) SettlementCalculationRange range,
		@Value(CHUNK_SIZE) int size
	) {
		return new SettlementTargetCalculationItemReader(source, window(month, businessDate, inputCutoffAt),
			SettlementTargetType.PAYMENT, size, range);
	}

	@Bean
	@StepScope
	public ItemStreamReader<SettlementCalculationInput> settlementRefundPartitionReader(
		DataSource source,
		@Value(MONTH) String month,
		@Value(BUSINESS_DATE_EXPRESSION) String businessDate,
		@Value(INPUT_CUTOFF_EXPRESSION) String inputCutoffAt,
		@Value(RANGE) SettlementCalculationRange range,
		@Value(CHUNK_SIZE) int size
	) {
		return new SettlementTargetCalculationItemReader(source, window(month, businessDate, inputCutoffAt),
			SettlementTargetType.REFUND, size, range);
	}
}
