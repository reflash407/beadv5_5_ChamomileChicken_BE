package jabaclass.settlement.infrastructure.batch.config;

import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.ChunkOrientedStepBuilder;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.interceptor.DefaultTransactionAttribute;

import jabaclass.settlement.application.port.external.PayoutPort;
import jabaclass.settlement.application.service.payout.PayoutAuditService;
import jabaclass.settlement.application.service.payout.PayoutConfirmationService;
import jabaclass.settlement.application.service.payout.PayoutDispatchService;
import jabaclass.settlement.application.service.payout.PayoutDispatchService.DispatchResult;
import jabaclass.settlement.application.service.payout.PayoutPolicy;
import jabaclass.settlement.application.service.payout.PayoutPreparationService;
import jabaclass.settlement.application.service.payout.PayoutSubmissionCircuit;
import jabaclass.settlement.application.service.payout.PayoutWebhookWorker;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.PayoutErrorCode;
import jabaclass.settlement.domain.repository.PayoutPreparationRepository;
import jabaclass.settlement.infrastructure.batch.listener.SettlementJobExecutionListener;
import jabaclass.settlement.infrastructure.batch.reader.PayoutCandidateItemReader;
import jabaclass.settlement.infrastructure.batch.reader.PayoutDispatchItemReader;
import jabaclass.settlement.infrastructure.batch.validator.SettlementAggregationJobParametersValidator;
import jabaclass.settlement.infrastructure.batch.writer.PayoutDispatchItemWriter;

@Configuration
@Profile("!benchmark-job1")
public class PayoutJobConfig {

	public static final String DISPATCH_JOB = "settlementTossPayoutJob";
	public static final String PARALLEL_DISPATCH_JOB = "settlementTossPayoutParallelJob";
	public static final String RECOVERY_JOB = "settlementTossPayoutRecoveryJob";
	public static final String AUDIT_JOB = "settlementTossPayoutAuditJob";

	@Bean
	public Job settlementTossPayoutJob(
		JobRepository repository, Step settlementOffsetStep, Step tossPayoutDispatchStep,
		SettlementJobExecutionListener listener
	) {
		return new JobBuilder(DISPATCH_JOB, repository)
			.validator(new SettlementAggregationJobParametersValidator())
			.listener(listener)
			.start(settlementOffsetStep)
			.next(tossPayoutDispatchStep)
			.build();
	}

	@Bean
	public Job settlementTossPayoutParallelJob(
		JobRepository repository, Step settlementOffsetStep, Step tossPayoutParallelDispatchStep,
		SettlementJobExecutionListener listener
	) {
		return new JobBuilder(PARALLEL_DISPATCH_JOB, repository)
			.validator(new SettlementAggregationJobParametersValidator())
			.listener(listener)
			.start(settlementOffsetStep)
			.next(tossPayoutParallelDispatchStep)
			.build();
	}

	@Bean
	public Job settlementTossPayoutRecoveryJob(
		JobRepository repository, Step tossPayoutRecoveryStep, SettlementJobExecutionListener listener
	) {
		return new JobBuilder(RECOVERY_JOB, repository)
			.listener(listener)
			.start(tossPayoutRecoveryStep)
			.build();
	}

	@Bean
	public Job settlementTossPayoutAuditJob(
		JobRepository repository, Step tossPayoutAuditStep, SettlementJobExecutionListener listener
	) {
		return new JobBuilder(AUDIT_JOB, repository)
			.listener(listener)
			.start(tossPayoutAuditStep)
			.build();
	}

	@Bean
	@Profile("!dev | !payout-benchmark-prepare")
	public Step tossPayoutDispatchStep(
		JobRepository repository, PlatformTransactionManager manager,
		PayoutDispatchItemReader reader, PayoutDispatchService dispatch, PayoutDispatchItemWriter writer
	) {
		return dispatchStep("tossPayoutDispatchStep", 1, repository, manager, reader, dispatch, writer).build();
	}

	@Bean
	@Profile("!payout-completion-order")
	public Step tossPayoutParallelDispatchStep(
		JobRepository repository, PlatformTransactionManager manager,
		PayoutDispatchItemReader reader, PayoutDispatchService dispatch, PayoutDispatchItemWriter writer,
		@Qualifier("tossPayoutProcessorExecutor") ThreadPoolTaskExecutor executor
	) {
		return dispatchStep("tossPayoutParallelDispatchStep", executor.getCorePoolSize(),
			repository, manager, reader, dispatch, writer).taskExecutor(executor).build();
	}

	@Bean
	public ThreadPoolTaskExecutor tossPayoutProcessorExecutor(
		@Value("${settlement.batch.payout.parallelism:4}") int parallelism,
		@Value("${settlement.batch.payout.max-parallelism:" + PayoutPolicy.DEFAULT_MAX_PARALLELISM + "}")
		int maxParallelism
	) {
		if (parallelism < 2 || parallelism > maxParallelism) {
			throw new BusinessException(PayoutErrorCode.PAYOUT_CONFIGURATION_INVALID);
		}
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setThreadNamePrefix("payout-processor-");
		executor.setCorePoolSize(parallelism);
		executor.setMaxPoolSize(parallelism);
		executor.setQueueCapacity(parallelism);
		executor.setWaitForTasksToCompleteOnShutdown(true);
		return executor;
	}

	private ChunkOrientedStepBuilder<UUID, DispatchResult> dispatchStep(
		String name, int chunkSize, JobRepository repository, PlatformTransactionManager manager,
		PayoutDispatchItemReader reader, PayoutDispatchService dispatch, PayoutDispatchItemWriter writer
	) {
		// Each item is one provider request with up to 100 payouts.
		return new StepBuilder(name, repository)
			.<UUID, DispatchResult>chunk(chunkSize)
			.transactionManager(manager)
			.transactionAttribute(new DefaultTransactionAttribute(TransactionDefinition.PROPAGATION_NOT_SUPPORTED))
			.reader(reader)
			.processor(dispatch::submitBatch)
			.writer(writer)
			.listener(reader);
	}

	@Bean
	public Step tossPayoutRecoveryStep(
		JobRepository repository, PlatformTransactionManager manager, PayoutConfirmationService confirmation,
		PayoutWebhookWorker webhook
	) {
		return step("tossPayoutRecoveryStep", repository, manager, (contribution, chunkContext) -> {
			webhook.process();
			confirmation.recover();
			confirmation.confirm();
			return RepeatStatus.FINISHED;
		});
	}

	@Bean
	public Step tossPayoutAuditStep(
		JobRepository repository, PlatformTransactionManager manager,
		@Qualifier("tossPayoutAuditTasklet") Tasklet task
	) {
		return step("tossPayoutAuditStep", repository, manager, task);
	}

	@Bean
	@StepScope
	public PayoutDispatchItemReader tossPayoutDispatchItemReader(
		DataSource dataSource, PayoutPreparationRepository store, PayoutPreparationService preparation, PayoutPort provider,
		PayoutPolicy policy, PayoutSubmissionCircuit circuit, @Value("#{jobParameters['settlementMonth']}") String month
	) {
		PayoutCandidateItemReader candidates = new PayoutCandidateItemReader(dataSource, month);
		return new PayoutDispatchItemReader(month, store, preparation, provider, policy, candidates, circuit);
	}

	@Bean
	public PayoutDispatchItemWriter tossPayoutDispatchItemWriter(
		PayoutDispatchService dispatch, PayoutDispatchItemReader reader
	) {
		return new PayoutDispatchItemWriter(dispatch, reader);
	}

	@Bean
	@StepScope
	public Tasklet tossPayoutAuditTasklet(
		PayoutAuditService audit, @Value("#{jobParameters['settlementMonth']}") String month
	) {
		return (contribution, chunkContext) -> {
			audit.audit(month);
			return RepeatStatus.FINISHED;
		};
	}

	private Step step(String name, JobRepository repository, PlatformTransactionManager manager, Tasklet task) {
		return new StepBuilder(name, repository).tasklet(task, manager)
			.transactionAttribute(new DefaultTransactionAttribute(TransactionDefinition.PROPAGATION_NOT_SUPPORTED))
			.build();
	}
}
