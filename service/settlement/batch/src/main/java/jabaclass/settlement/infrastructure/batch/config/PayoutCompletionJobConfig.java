package jabaclass.settlement.infrastructure.batch.config;

import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.interceptor.DefaultTransactionAttribute;

import jabaclass.settlement.application.service.payout.PayoutDispatchService;
import jabaclass.settlement.infrastructure.batch.reader.PayoutDispatchItemReader;
import jabaclass.settlement.infrastructure.batch.tasklet.PayoutCompletionTasklet;
import jabaclass.settlement.infrastructure.batch.writer.PayoutDispatchItemWriter;

@Configuration
@Profile("payout-completion-order & !benchmark-job1")
public class PayoutCompletionJobConfig {

	@Bean
	public Step tossPayoutParallelDispatchStep(
		JobRepository repository, PlatformTransactionManager manager,
		PayoutDispatchItemReader reader, PayoutDispatchService dispatch, PayoutDispatchItemWriter writer,
		@Qualifier("tossPayoutProcessorExecutor") ThreadPoolTaskExecutor executor
	) {
		return new StepBuilder("tossPayoutParallelDispatchStep", repository)
			.tasklet(new PayoutCompletionTasklet(reader, dispatch::submitBatch, writer, executor), manager)
			.transactionAttribute(new DefaultTransactionAttribute(TransactionDefinition.PROPAGATION_NOT_SUPPORTED))
			.stream(reader)
			.listener(reader)
			.build();
	}
}
