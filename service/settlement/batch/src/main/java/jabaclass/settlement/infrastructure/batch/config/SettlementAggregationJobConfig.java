package jabaclass.settlement.infrastructure.batch.config;

import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.listener.StepListener;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.PlatformTransactionManager;

import jabaclass.settlement.application.usecase.SettlementAggregationUseCase;
import jabaclass.settlement.infrastructure.batch.listener.SettlementBatchTimingListener;
import jabaclass.settlement.infrastructure.batch.listener.SettlementJobExecutionListener;
import jabaclass.settlement.infrastructure.batch.reader.SettlementAggregationIdItemReader;
import jabaclass.settlement.infrastructure.batch.validator.SettlementAggregationJobParametersValidator;
import jabaclass.settlement.infrastructure.batch.writer.SettlementAggregationItemWriter;

@Configuration
@Profile("!benchmark-job1")
public class SettlementAggregationJobConfig {

	@Bean
	public Job settlementAggregationJob(
		JobRepository repository,
		Step settlementAggregationStep,
		SettlementJobExecutionListener listener
	) {
		return new JobBuilder("settlementAggregationJob", repository)
			.validator(new SettlementAggregationJobParametersValidator())
			.listener(listener)
			.start(settlementAggregationStep)
			.build();
	}

	@Bean
	public Step settlementAggregationStep(
		JobRepository repository,
		PlatformTransactionManager tx,
		@Qualifier("settlementAggregationIdReader") ItemStreamReader<UUID> reader,
		@Qualifier("settlementAggregationItemWriter") SettlementAggregationItemWriter writer,
		SettlementBatchTimingListener timing,
		@Value("${settlement.batch.aggregate.chunk-size:30}") int size
	) {
		return new StepBuilder("settlementAggregationStep", repository)
			.<UUID, UUID>chunk(size)
			.transactionManager(tx)
			.reader(reader)
			.writer(writer)
			.listener((StepListener)timing)
			.build();
	}

	@Bean
	@StepScope
	public ItemStreamReader<UUID> settlementAggregationIdReader(
		DataSource source,
		@Value("#{jobParameters['settlementMonth']}") String month,
		@Value("${settlement.batch.aggregate.chunk-size:30}") int size
	) {
		return new SettlementAggregationIdItemReader(
			source,
			month,
			size
		);
	}

	@Bean
	@StepScope
	public SettlementAggregationItemWriter settlementAggregationItemWriter(
		SettlementAggregationUseCase aggregation,
		@Value("#{jobParameters['settlementMonth']}") String month
	) {
		return new SettlementAggregationItemWriter(aggregation, month);
	}
}
