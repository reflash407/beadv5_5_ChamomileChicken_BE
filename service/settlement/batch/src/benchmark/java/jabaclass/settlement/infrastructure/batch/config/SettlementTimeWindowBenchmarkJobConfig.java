package jabaclass.settlement.infrastructure.batch.config;

import static jabaclass.settlement.infrastructure.batch.config.SettlementCalculateJobConfig.BUSINESS_DATE_EXPRESSION;
import static jabaclass.settlement.infrastructure.batch.config.SettlementCalculateJobConfig.CHUNK_SIZE;
import static jabaclass.settlement.infrastructure.batch.config.SettlementCalculateJobConfig.INPUT_CUTOFF_EXPRESSION;

import java.time.Instant;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.PlatformTransactionManager;

import jabaclass.settlement.application.service.calculation.SettlementCalculationChunk;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.domain.repository.SettlementCalculationRepository;
import jabaclass.settlement.infrastructure.batch.listener.SettlementBatchTimingListener;
import jabaclass.settlement.infrastructure.batch.listener.SettlementJobExecutionListener;
import jabaclass.settlement.infrastructure.batch.reader.SettlementTimeWindowReaders;
import jabaclass.settlement.infrastructure.batch.reader.SettlementTimeWindowReaders.Candidate;
import jabaclass.settlement.infrastructure.batch.writer.SettlementTimeWindowCalculationWriter;

@Configuration
@Profile("benchmark-job1 & benchmark-job1-time-reader")
public class SettlementTimeWindowBenchmarkJobConfig {

	public static final String JOB_NAME = "settlementTimeWindowBenchmarkJob";

	@Bean
	public Job settlementTimeWindowBenchmarkJob(
		JobRepository repository,
		PlatformTransactionManager tx,
		SettlementJobExecutionListener listener,
		SettlementBatchTimingListener timing,
		@Value(CHUNK_SIZE) int size,
		@Qualifier("timeWindowSellerReader") ItemStreamReader<UUID> sellerReader,
		@Qualifier("settlementPreparationWriter") ItemWriter<UUID> sellerWriter,
		@Qualifier("legacySettlementCalculationStep") Step legacy,
		@Qualifier("timeWindowPaymentReader") ItemStreamReader<Candidate> paymentReader,
		@Qualifier("timeWindowRefundReader") ItemStreamReader<Candidate> refundReader,
		SettlementTimeWindowCalculationWriter writer
	) {
		Step preparation = SettlementCalculateJobConfig.preparationStep(
			repository, tx, sellerReader, sellerWriter, timing, size);
		Step payment = SettlementCalculateJobConfig.calculationStep(
			"settlementPaymentTargetCalculationStep", repository, tx, paymentReader, writer, timing, size);
		Step refund = SettlementCalculateJobConfig.calculationStep(
			"settlementRefundTargetCalculationStep", repository, tx, refundReader, writer, timing, size);
		return SettlementCalculateJobConfig.buildJob(JOB_NAME, repository, preparation, legacy, payment, refund, listener);
	}

	@Bean
	@StepScope
	public SettlementTimeWindowReaders settlementTimeWindowReaders(
		DataSource source,
		@Value("#{jobParameters['settlementMonth']}") String month,
		@Value(BUSINESS_DATE_EXPRESSION) String businessDate,
		@Value(INPUT_CUTOFF_EXPRESSION) String cutoff,
		@Value("${settlement.benchmark.job1.created-from}") String createdFrom,
		@Value(CHUNK_SIZE) int size
	) {
		return new SettlementTimeWindowReaders(source,
			SettlementCalculateJobConfig.window(month, businessDate, cutoff), Instant.parse(createdFrom), size);
	}

	@Bean
	@StepScope
	public ItemStreamReader<UUID> timeWindowSellerReader(SettlementTimeWindowReaders readers) {
		return readers.preparation();
	}

	@Bean
	@StepScope
	public ItemStreamReader<Candidate> timeWindowPaymentReader(SettlementTimeWindowReaders readers) {
		return readers.calculation(SettlementTargetType.PAYMENT);
	}

	@Bean
	@StepScope
	public ItemStreamReader<Candidate> timeWindowRefundReader(SettlementTimeWindowReaders readers) {
		return readers.calculation(SettlementTargetType.REFUND);
	}

	@Bean
	@StepScope
	public SettlementTimeWindowCalculationWriter settlementTimeWindowCalculationWriter(
		SettlementCalculationChunk calculation,
		SettlementCalculationRepository repository,
		@Value("#{jobParameters['settlementMonth']}") String month
	) {
		return new SettlementTimeWindowCalculationWriter(repository, inputs -> {
			SettlementCalculationChunk.Result result = calculation.calculate(month, inputs);
			repository.insertCalculations(result.calculations());
			return result;
		}, null);
	}
}
