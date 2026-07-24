package jabaclass.settlement.infrastructure.batch.partition;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.util.Locale;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationPartitioner.Plan;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationWindow;
import jabaclass.settlement.infrastructure.persistence.SettlementCalculationPartitionRepository;

public final class SettlementJob1PlanningProbe {

	private SettlementJob1PlanningProbe() {
	}

	public static void main(String[] arguments) {
		String address = arguments[0];
		String month = arguments[1];
		Instant cutoff = Instant.parse(arguments[2]);
		long rowsPerPartition = Long.parseLong(arguments[3]);
		String password = System.getenv("BENCH_DB_PASSWORD");
		DriverManagerDataSource dataSource = new DriverManagerDataSource(
			"jdbc:postgresql://" + address + "/settlement_benchmark", "benchmark",
			password == null || password.isEmpty() ? "benchmark-local-only" : password);
		JdbcTemplate jdbc = new JdbcTemplate(dataSource);
		SettlementCalculationPartitionPlanner planner = switch (arguments[4]) {
			case "exact" -> new SettlementExactCalculationPartitionPlanner(
				new SettlementCalculationPartitionRepository(jdbc));
			case "hourly" -> new SettlementHourlyCalculationPartitionPlanner(
				new SettlementHourlyPlanningQueries(jdbc),
				new SettlementHourlyPartitionBoundarySelector(new BigDecimal("1.4")));
			default -> throw new IllegalArgumentException("Unknown planning strategy: " + arguments[4]);
		};
		SettlementCalculationWindow window = new SettlementCalculationWindow(month, YearMonth.parse(month).atEndOfMonth(), cutoff);
		DataSourceTransactionManager manager = new DataSourceTransactionManager(dataSource);
		manager.setEnforceReadOnly(true);
		TransactionTemplate transaction = new TransactionTemplate(manager);
		transaction.setReadOnly(true);
		transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
		Measurement measured = transaction.execute(status -> {
			long start = System.nanoTime();
			Plan plan = planner.plan(window, SettlementTargetType.PAYMENT, rowsPerPartition);
			return new Measurement(plan, System.nanoTime() - start);
		});
		System.out.printf(Locale.ROOT, "[JOB1_PLANNING_RESULT] %d %d %.3f%n",
			measured.plan().candidateCount(), measured.plan().boundaries().size() + 1, measured.nanos() / 1_000_000.0);
	}

	private record Measurement(Plan plan, long nanos) {
	}
}
