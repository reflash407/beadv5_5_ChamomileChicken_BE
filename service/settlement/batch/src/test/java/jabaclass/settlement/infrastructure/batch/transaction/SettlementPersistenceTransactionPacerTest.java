package jabaclass.settlement.infrastructure.batch.transaction;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.repository.support.ResourcelessJobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.support.ListItemReader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class SettlementPersistenceTransactionPacerTest {

	@Test
	void waitsBetweenCommittedChunksWithoutAHeldDatabaseConnection() throws Exception {
		EmbeddedDatabase database = new EmbeddedDatabaseBuilder()
			.setType(EmbeddedDatabaseType.H2).generateUniqueName(true).build();
		try {
			JdbcTemplate jdbc = new JdbcTemplate(database);
			jdbc.execute("CREATE TABLE saved_settlements (id integer PRIMARY KEY)");
			AtomicLong clock = new AtomicLong();
			List<Long> chunkStartMillis = new ArrayList<>();
			List<Long> waitingMillis = new ArrayList<>();
			SettlementPersistenceTransactionPacer manager = new SettlementPersistenceTransactionPacer(
				new JdbcTransactionManager(database), 2, 20, clock::get, wait -> {
					assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
					assertThat(TransactionSynchronizationManager.hasResource(database)).isFalse();
					assertThat(jdbc.queryForObject("SELECT count(*) FROM saved_settlements", Integer.class))
						.isEqualTo(2);
					waitingMillis.add(TimeUnit.NANOSECONDS.toMillis(wait));
					clock.addAndGet(wait);
				}
			);
			Step step = new StepBuilder("persistence", new ResourcelessJobRepository())
				.<Integer, Integer>chunk(2)
				.transactionManager(manager)
				.reader(new ListItemReader<>(new ArrayList<>(List.of(1, 2, 3, 4, 5))))
				.writer(chunk -> {
					assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
					chunkStartMillis.add(TimeUnit.NANOSECONDS.toMillis(clock.get()));
					for (Integer settlement : chunk) {
						jdbc.update("INSERT INTO saved_settlements VALUES (?)", settlement);
					}
					clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(chunkStartMillis.size() == 2 ? 120 : 30));
				})
				.build();
			StepExecution execution = new StepExecution(1, "persistence",
				new JobExecution(1, new JobInstance(1, "settlement"), new JobParameters()));

			step.execute(execution);

			assertThat(execution.getStatus()).isEqualTo(BatchStatus.COMPLETED);
			assertThat(execution.getWriteCount()).isEqualTo(5);
			assertThat(chunkStartMillis).containsExactly(0L, 100L, 220L);
			assertThat(waitingMillis).containsExactly(70L);
			assertThat(jdbc.queryForObject("SELECT count(*) FROM saved_settlements", Integer.class)).isEqualTo(5);
		} finally {
			database.shutdown();
		}
	}
}
