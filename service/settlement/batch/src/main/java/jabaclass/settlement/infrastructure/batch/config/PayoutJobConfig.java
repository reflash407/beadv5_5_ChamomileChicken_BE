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
import jabaclass.settlement.application.service.payout.PayoutConfirmationService;
import jabaclass.settlement.application.service.payout.PayoutDispatchService;
import jabaclass.settlement.application.service.payout.PayoutDispatchService.DispatchResult;
import jabaclass.settlement.application.service.payout.PayoutPolicy;
import jabaclass.settlement.application.service.payout.PayoutPreparationService;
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




	private Step step(String name, JobRepository repository, PlatformTransactionManager manager, Tasklet task) {
		return new StepBuilder(name, repository).tasklet(task, manager)
			.transactionAttribute(new DefaultTransactionAttribute(TransactionDefinition.PROPAGATION_NOT_SUPPORTED))
			.build();
	}
}
