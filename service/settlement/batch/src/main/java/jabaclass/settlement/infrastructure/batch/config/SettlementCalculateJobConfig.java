package jabaclass.settlement.infrastructure.batch.config;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.listener.JobExecutionListener;
import org.springframework.batch.core.listener.StepListener;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

import jabaclass.settlement.application.dto.calculation.SettlementCalculationInput;
import jabaclass.settlement.application.service.calculation.SettlementMonthlyPreparationService;
import jabaclass.settlement.application.usecase.SettlementCalculationUseCase;
import jabaclass.settlement.domain.model.LegacySettlementCalculationLink;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.domain.repository.SettlementCalculationRepository;
import jabaclass.settlement.infrastructure.batch.listener.SettlementBatchTimingListener;
import jabaclass.settlement.infrastructure.batch.listener.SettlementJobExecutionListener;
import jabaclass.settlement.infrastructure.batch.reader.LegacySettlementCalculationItemReader;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationWindow;
import jabaclass.settlement.infrastructure.batch.reader.SettlementPreparationSellerItemReader;
import jabaclass.settlement.infrastructure.batch.reader.SettlementTargetCalculationItemReader;
import jabaclass.settlement.infrastructure.batch.writer.SettlementCalculationWriter;

@Configuration
public class SettlementCalculateJobConfig {

	static final String CHUNK_SIZE = "${settlement.batch.calculate.chunk-size:1000}";
	public static final String JOB_NAME = "settlementCalculateJob";
	static final String BUSINESS_DATE_EXPRESSION = "#{jobExecutionContext['businessDate']}";
	static final String INPUT_CUTOFF_EXPRESSION = "#{jobExecutionContext['inputCutoffAt']}";

	@Bean
	public Job settlementCalculateJob(
		JobRepository repository,
		Step settlementMonthlyPreparationStep,
		Step legacySettlementCalculationStep,
		Step settlementPaymentTargetCalculationStep,
		Step settlementRefundTargetCalculationStep,
		SettlementJobExecutionListener listener
	) {
		return buildJob(JOB_NAME, repository, settlementMonthlyPreparationStep, legacySettlementCalculationStep,
			settlementPaymentTargetCalculationStep, settlementRefundTargetCalculationStep, listener);
	}

	static Job buildJob(
		String name,
		JobRepository repository,
		Step preparation,
		Step legacy,
		Step payment,
		Step refund,
		SettlementJobExecutionListener listener
	) {
		return new JobBuilder(name, repository)
			.listener(listener)
			.listener(windowListener())
			.start(preparation)
			.next(legacy)
			.next(payment)
			.next(refund)
			.build();
	}

	static JobExecutionListener windowListener() {
		return new JobExecutionListener() {
			@Override
			public void beforeJob(JobExecution execution) {
				String dateKey = SettlementCalculationWindow.BUSINESS_DATE_PARAMETER;
				String cutoffKey = SettlementCalculationWindow.INPUT_CUTOFF_PARAMETER;
				if (!execution.getExecutionContext().containsKey(cutoffKey)) {
					SettlementCalculationWindow window = SettlementCalculationWindow.resolve(
						execution.getJobParameters().getString("settlementMonth"),
						execution.getJobParameters().getString(dateKey),
						execution.getJobParameters().getString(cutoffKey),
						execution.getCreateTime().atZone(ZoneId.systemDefault()).toInstant()
					);
					execution.getExecutionContext().putString(dateKey, window.businessDate().toString());
					execution.getExecutionContext().putString(cutoffKey, window.inputCutoffAt().toString());
				}
			}
		};
	}

	@Bean
	@StepScope
	public SettlementCalculationWriter settlementCalculationWriter(
		SettlementCalculationUseCase calculation,
		@Value("#{jobParameters['settlementMonth']}") String month
	) {
		return new SettlementCalculationWriter(calculation, month);
	}

	@Bean
	@StepScope
	public ItemStreamReader<UUID> settlementPreparationSellerReader(
		DataSource source,
		@Value("#{jobParameters['settlementMonth']}") String month,
		@Value(BUSINESS_DATE_EXPRESSION) String businessDate,
		@Value(INPUT_CUTOFF_EXPRESSION) String inputCutoffAt,
		@Value(CHUNK_SIZE) int size
	) {
		return new SettlementPreparationSellerItemReader(source, window(month, businessDate, inputCutoffAt), size);
	}

	@Bean
	@StepScope
	public ItemWriter<UUID> settlementPreparationWriter(
		SettlementMonthlyPreparationService preparation,
		@Value("#{jobParameters['settlementMonth']}") String month
	) {
		return chunk -> preparation.prepare(month, chunk.getItems());
	}

	@Bean
	public Step settlementMonthlyPreparationStep(
		JobRepository repository,
		PlatformTransactionManager tx,
		@Qualifier("settlementPreparationSellerReader") ItemStreamReader<UUID> reader,
		@Qualifier("settlementPreparationWriter") ItemWriter<UUID> writer,
		SettlementBatchTimingListener timing,
		@Value(CHUNK_SIZE) int size
	) {
		return preparationStep(repository, tx, reader, writer, timing, size);
	}

	static Step preparationStep(
		JobRepository repository,
		PlatformTransactionManager tx,
		ItemStreamReader<UUID> reader,
		ItemWriter<UUID> writer,
		SettlementBatchTimingListener timing,
		int size
	) {
		return new StepBuilder("settlementMonthlyPreparationStep", repository)
			.<UUID, UUID>chunk(size)
			.transactionManager(tx)
			.reader(reader)
			.writer(writer)
			.listener((StepListener)timing)
			.build();
	}

	@Bean
	@StepScope
	public ItemStreamReader<LegacySettlementCalculationLink> legacySettlementCalculationReader(
		DataSource source,
		@Value("#{jobParameters['settlementMonth']}") String month,
		@Value(BUSINESS_DATE_EXPRESSION) String businessDate,
		@Value(INPUT_CUTOFF_EXPRESSION) String inputCutoffAt,
		@Value(CHUNK_SIZE) int size
	) {
		return new LegacySettlementCalculationItemReader(source, window(month, businessDate, inputCutoffAt), size);
	}

	@Bean
	public Step legacySettlementCalculationStep(
		JobRepository repository,
		PlatformTransactionManager tx,
		@Qualifier("legacySettlementCalculationReader") ItemStreamReader<LegacySettlementCalculationLink> reader,
		SettlementCalculationRepository calculations,
		@Value(CHUNK_SIZE) int size
	) {
		return new StepBuilder("legacySettlementCalculationStep", repository)
			.<LegacySettlementCalculationLink, LegacySettlementCalculationLink>chunk(size)
			.transactionManager(tx)
			.reader(reader)
			.writer(chunk -> calculations.linkLegacyCalculations(chunk.getItems()))
			.build();
	}

	@Bean
	public Step settlementPaymentTargetCalculationStep(
		JobRepository repository,
		PlatformTransactionManager tx,
		@Qualifier("saleReader") ItemStreamReader<SettlementCalculationInput> reader,
		SettlementCalculationWriter writer,
		SettlementBatchTimingListener timing,
		@Value(CHUNK_SIZE) int size
	) {
		return calculationStep("settlementPaymentTargetCalculationStep", repository, tx, reader, writer, timing, size);
	}

	@Bean
	public Step settlementRefundTargetCalculationStep(
		JobRepository repository,
		PlatformTransactionManager tx,
		@Qualifier("refundReader") ItemStreamReader<SettlementCalculationInput> reader,
		SettlementCalculationWriter writer,
		SettlementBatchTimingListener timing,
		@Value(CHUNK_SIZE) int size
	) {
		return calculationStep("settlementRefundTargetCalculationStep", repository, tx, reader, writer, timing, size);
	}

	static <T> Step calculationStep(
		String name,
		JobRepository repository,
		PlatformTransactionManager tx,
		ItemStreamReader<T> reader,
		ItemWriter<T> writer,
		SettlementBatchTimingListener timing,
		int size
	) {
		return new StepBuilder(name, repository)
			.<T, T>chunk(size)
			.transactionManager(tx)
			.reader(reader)
			.writer(writer)
			.listener((StepListener)timing)
			.build();
	}

	@Bean
	@StepScope
	public ItemStreamReader<SettlementCalculationInput> saleReader(
		DataSource source,
		@Value("#{jobParameters['settlementMonth']}") String month,
		@Value(BUSINESS_DATE_EXPRESSION) String businessDate,
		@Value(INPUT_CUTOFF_EXPRESSION) String inputCutoffAt,
		@Value(CHUNK_SIZE) int size
	) {
		return new SettlementTargetCalculationItemReader(
			source,
			window(month, businessDate, inputCutoffAt),
			SettlementTargetType.PAYMENT,
			size
		);
	}

	@Bean
	@StepScope
	public ItemStreamReader<SettlementCalculationInput> refundReader(
		DataSource source,
		@Value("#{jobParameters['settlementMonth']}") String month,
		@Value(BUSINESS_DATE_EXPRESSION) String businessDate,
		@Value(INPUT_CUTOFF_EXPRESSION) String inputCutoffAt,
		@Value(CHUNK_SIZE) int size
	) {
		return new SettlementTargetCalculationItemReader(
			source,
			window(month, businessDate, inputCutoffAt),
			SettlementTargetType.REFUND,
			size
		);
	}

	static SettlementCalculationWindow window(String month, String businessDate, String inputCutoffAt) {
		return new SettlementCalculationWindow(month, LocalDate.parse(businessDate), Instant.parse(inputCutoffAt));
	}
}
