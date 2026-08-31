package jabaclass.settlement.infrastructure.batch.config;

import javax.sql.DataSource;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.listener.StepListener;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientOptionsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import jabaclass.settlement.application.usecase.SettlementAggregationUseCase;
import jabaclass.settlement.domain.model.SettlementCalculationForAggregation;
import jabaclass.settlement.domain.model.settlement.SettlementAggregationTotals;
import jabaclass.settlement.domain.repository.SettlementAggregationBuffer;
import jabaclass.settlement.infrastructure.batch.listener.SettlementBatchTimingListener;
import jabaclass.settlement.infrastructure.batch.listener.SettlementJobExecutionListener;
import jabaclass.settlement.infrastructure.batch.listener.SettlementRedisBufferListener;
import jabaclass.settlement.infrastructure.batch.reader.SettlementRedisCalculationItemReader;
import jabaclass.settlement.infrastructure.batch.reader.SettlementRedisTotalsItemReader;
import jabaclass.settlement.infrastructure.batch.transaction.SettlementPersistenceTransactionPacer;
import jabaclass.settlement.infrastructure.batch.validator.SettlementAggregationJobParametersValidator;
import jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldRangeCalculationAggregator;
import jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBitfieldScanCalculationAggregator;
import jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisBufferWithFeeStatements;
import jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisFeeBitfieldRangeAggregator;
import jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisFeeBitfieldScanAggregator;
import jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisFeeStatements;
import jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisLuaCalculationAggregator;
import jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisLuaHashCalculationAggregator;
import jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisLuaNetDerivedCalculationAggregator;
import jabaclass.settlement.infrastructure.persistence.redis.SettlementRedisPipelineCalculationAggregator;

@Configuration
@Profile("redis-aggregation & !benchmark-job1")
public class SettlementRedisAggregationJobConfig {

	public static final String JOB_NAME = "settlementRedisAggregationJob";
	private static final String REDIS_READ_SIZE = "${settlement.batch.aggregate.redis-batch-size:1000}";
	private static final String REDIS_SAVE_SIZE = "${settlement.batch.aggregate.redis-save-size:500}";
	private static final String REDIS_SAVE_ROWS_PER_SECOND = "${settlement.batch.aggregate.redis-save-rows-per-second:0}";
	private static final String REDIS_IMPLEMENTATION = "settlement.batch.aggregate.redis-implementation";

	@Bean
	public SettlementRedisFeeStatements settlementRedisFeeStatements(StringRedisTemplate redis) {
		return new SettlementRedisFeeStatements(redis);
	}

	@Bean
	public LettuceClientOptionsBuilderCustomizer settlementRedisClientOptions() {
		return options -> options.autoReconnect(false);
	}

	@Bean
	public Job settlementRedisAggregationJob(
		JobRepository repository,
		@Qualifier("settlementRedisAggregationStep") Step accumulate,
		@Qualifier("settlementRedisPersistenceStep") Step persist,
		SettlementJobExecutionListener listener,
		SettlementAggregationBuffer buffer
	) {
		// Redis 임시 합계는 실행에 한정된다. 실패 후에는 새 실행이 미정산 계산부터 다시 읽는다.
		return new JobBuilder(JOB_NAME, repository)
			.preventRestart()
			.validator(new SettlementAggregationJobParametersValidator())
			.listener(listener)
			.listener(new SettlementRedisBufferListener(buffer))
			.start(accumulate)
			.next(persist)
			.build();
	}

	@Bean
	public Step settlementRedisAggregationStep(
		JobRepository repository,
		PlatformTransactionManager tx,
		@Qualifier("settlementRedisCalculationReader") ItemStreamReader<SettlementCalculationForAggregation> reader,
		@Qualifier("settlementRedisCalculationWriter") ItemWriter<SettlementCalculationForAggregation> writer,
		SettlementBatchTimingListener timing,
		@Value(REDIS_READ_SIZE) int size
	) {
		return new StepBuilder("settlementRedisAggregationStep", repository)
			.<SettlementCalculationForAggregation, SettlementCalculationForAggregation>chunk(size)
			.transactionManager(tx)
			.reader(reader)
			.writer(writer)
			.listener((StepListener)timing)
			.build();
	}

	@Bean
	public Step settlementRedisPersistenceStep(
		JobRepository repository,
		PlatformTransactionManager tx,
		@Qualifier("settlementRedisTotalsReader") ItemStreamReader<SettlementAggregationTotals> reader,
		@Qualifier("settlementRedisTotalsWriter") ItemWriter<SettlementAggregationTotals> writer,
		SettlementBatchTimingListener timing,
		@Value(REDIS_SAVE_SIZE) int size,
		@Value(REDIS_SAVE_ROWS_PER_SECOND) int rowsPerSecond
	) {
		if (rowsPerSecond < 0) {
			throw new IllegalArgumentException("정산 저장의 초당 건수 제한은 음수일 수 없습니다.");
		}
		PlatformTransactionManager persistenceTransactionManager = rowsPerSecond == 0
			? tx : new SettlementPersistenceTransactionPacer(tx, size, rowsPerSecond);
		return new StepBuilder("settlementRedisPersistenceStep", repository)
			.<SettlementAggregationTotals, SettlementAggregationTotals>chunk(size)
			.transactionManager(persistenceTransactionManager)
			.reader(reader)
			.writer(writer)
			.listener((StepListener)timing)
			.build();
	}

	@Bean
	@ConditionalOnProperty(name = REDIS_IMPLEMENTATION, havingValue = "pipeline")
	public SettlementAggregationBuffer settlementRedisPipelineBuffer(
		StringRedisTemplate redis, SettlementRedisFeeStatements fees
	) {
		return new SettlementRedisBufferWithFeeStatements(new SettlementRedisPipelineCalculationAggregator(redis), fees);
	}

	@Bean
	@ConditionalOnProperty(name = REDIS_IMPLEMENTATION, havingValue = "lua")
	public SettlementAggregationBuffer settlementRedisLuaBuffer(
		StringRedisTemplate redis, SettlementRedisFeeStatements fees
	) {
		return new SettlementRedisBufferWithFeeStatements(new SettlementRedisLuaCalculationAggregator(redis), fees);
	}

	@Bean
	@ConditionalOnProperty(name = REDIS_IMPLEMENTATION, havingValue = "lua-net-derived")
	public SettlementAggregationBuffer settlementRedisLuaNetDerivedBuffer(
		StringRedisTemplate redis, SettlementRedisFeeStatements fees
	) {
		return new SettlementRedisBufferWithFeeStatements(new SettlementRedisLuaNetDerivedCalculationAggregator(redis), fees);
	}

	@Bean
	@ConditionalOnProperty(name = REDIS_IMPLEMENTATION, havingValue = "lua-hash-scan")
	public SettlementAggregationBuffer settlementRedisLuaHashBuffer(
		StringRedisTemplate redis, SettlementRedisFeeStatements fees
	) {
		return new SettlementRedisBufferWithFeeStatements(new SettlementRedisLuaHashCalculationAggregator(redis), fees);
	}

	@Bean
	@ConditionalOnProperty(name = REDIS_IMPLEMENTATION, havingValue = "bitfield-scan")
	public SettlementAggregationBuffer settlementRedisBitfieldScanBuffer(
		StringRedisTemplate redis, SettlementRedisFeeStatements fees
	) {
		return new SettlementRedisBufferWithFeeStatements(new SettlementRedisBitfieldScanCalculationAggregator(redis), fees);
	}

	@Bean
	@ConditionalOnProperty(name = REDIS_IMPLEMENTATION, havingValue = "bitfield-range")
	public SettlementAggregationBuffer settlementRedisBitfieldRangeBuffer(
		StringRedisTemplate redis, SettlementRedisFeeStatements fees
	) {
		return new SettlementRedisBufferWithFeeStatements(new SettlementRedisBitfieldRangeCalculationAggregator(redis), fees);
	}

	@Bean
	@ConditionalOnProperty(name = REDIS_IMPLEMENTATION, havingValue = "bitfield-fee-range", matchIfMissing = true)
	public SettlementAggregationBuffer settlementRedisFeeBitfieldRangeBuffer(StringRedisTemplate redis) {
		return new SettlementRedisFeeBitfieldRangeAggregator(redis);
	}

	@Bean
	@ConditionalOnProperty(name = REDIS_IMPLEMENTATION, havingValue = "bitfield-fee-scan")
	public SettlementAggregationBuffer settlementRedisFeeBitfieldScanBuffer(StringRedisTemplate redis) {
		return new SettlementRedisFeeBitfieldScanAggregator(redis);
	}

	@Bean
	@ConditionalOnProperty(name = REDIS_IMPLEMENTATION, havingValue = "bitfield-fee-scan-ordered")
	public SettlementAggregationBuffer settlementRedisOrderedFeeBitfieldScanBuffer(StringRedisTemplate redis) {
		return new SettlementRedisFeeBitfieldScanAggregator(redis, true);
	}

	@Bean
	@StepScope
	public ItemStreamReader<SettlementCalculationForAggregation> settlementRedisCalculationReader(
		DataSource source,
		@Value("#{jobParameters['settlementMonth']}") String month,
		@Value(REDIS_READ_SIZE) int size
	) {
		return new SettlementRedisCalculationItemReader(source, month, size);
	}

	@Bean
	@StepScope
	public ItemWriter<SettlementCalculationForAggregation> settlementRedisCalculationWriter(
		SettlementAggregationBuffer buffer,
		@Value("#{jobExecutionContext['settlementRedisRunKey']}") String runKey
	) {
		return chunk -> buffer.append(runKey, chunk.getItems());
	}

	@Bean
	@StepScope
	public ItemStreamReader<SettlementAggregationTotals> settlementRedisTotalsReader(
		SettlementAggregationBuffer buffer,
		@Value("#{jobExecutionContext['settlementRedisRunKey']}") String runKey,
		@Value(REDIS_SAVE_SIZE) int size
	) {
		return new SettlementRedisTotalsItemReader(buffer, runKey, size);
	}

	@Bean
	@StepScope
	public ItemWriter<SettlementAggregationTotals> settlementRedisTotalsWriter(
		SettlementAggregationUseCase aggregation,
		@Value("#{jobParameters['settlementMonth']}") String month
	) {
		return chunk -> aggregation.finalizeSettlements(month, chunk.getItems());
	}
}
