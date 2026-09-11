package jabaclass.settlement.infrastructure.batch.config;

import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.PlatformTransactionManager;

import jabaclass.settlement.application.service.payout.SettlementOffsetService;
import jabaclass.settlement.infrastructure.batch.reader.SettlementOffsetCandidateItemReader;

@Configuration
@Profile("!benchmark-job1")
public class SettlementOffsetStepConfig {

	private static final int CHUNK_SIZE = 100;

	@Bean
	public Step settlementOffsetStep(
		JobRepository repository, PlatformTransactionManager manager,
		@Qualifier("settlementOffsetReader") ItemStreamReader<UUID> reader,
		@Qualifier("settlementOffsetWriter") ItemWriter<UUID> writer
	) {
		return new StepBuilder("settlementOffsetStep", repository)
			.<UUID, UUID>chunk(CHUNK_SIZE)
			.transactionManager(manager)
			.reader(reader)
			.writer(writer)
			.build();
	}

	@Bean
	@StepScope
	public ItemStreamReader<UUID> settlementOffsetReader(
		DataSource dataSource, @Value("#{jobParameters['settlementMonth']}") String month
	) {
		return new SettlementOffsetCandidateItemReader(dataSource, month, CHUNK_SIZE);
	}

	@Bean
	@StepScope
	public ItemWriter<UUID> settlementOffsetWriter(
		SettlementOffsetService service, @Value("#{jobParameters['settlementMonth']}") String month
	) {
		return chunk -> service.apply(month, List.copyOf(chunk.getItems()));
	}
}
