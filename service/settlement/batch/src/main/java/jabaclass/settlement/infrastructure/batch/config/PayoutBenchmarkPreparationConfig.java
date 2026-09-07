package jabaclass.settlement.infrastructure.batch.config;

import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.interceptor.DefaultTransactionAttribute;

import jabaclass.settlement.infrastructure.batch.reader.PayoutDispatchItemReader;

@Configuration
@Profile("dev & payout-benchmark-prepare & !benchmark-job1")
public class PayoutBenchmarkPreparationConfig {

	@Bean
	public Step tossPayoutDispatchStep(
		JobRepository repository, PlatformTransactionManager manager,
		PayoutDispatchItemReader reader
	) {
		Tasklet tasklet = (contribution, context) -> {
			if (reader.read() == null) {
				return RepeatStatus.FINISHED;
			}
			contribution.incrementWriteCount(1);
			return RepeatStatus.CONTINUABLE;
		};
		return new StepBuilder("tossPayoutDispatchStep", repository).tasklet(tasklet, manager)
			.transactionAttribute(new DefaultTransactionAttribute(TransactionDefinition.PROPAGATION_NOT_SUPPORTED))
			.stream(reader)
			.build();
	}
}
