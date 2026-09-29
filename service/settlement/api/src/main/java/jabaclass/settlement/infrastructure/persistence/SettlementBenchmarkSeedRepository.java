package jabaclass.settlement.infrastructure.persistence;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

@Profile("benchmark-seed & dev")
@Repository
@RequiredArgsConstructor
public class SettlementBenchmarkSeedRepository {

	private final JdbcTemplate jdbcTemplate;
	private final Environment environment;

	@Transactional(rollbackFor = IOException.class)
	public void seed(String plan, boolean prepareHistory, boolean prepareCalculations) throws IOException {
		jdbcTemplate.queryForObject("select set_config('benchmark.seed_plan', ?, true)", String.class, plan);
		jdbcTemplate.queryForObject("select set_config('benchmark.prepare_calculations', ?, true)", String.class,
			Boolean.toString(prepareCalculations));
		boolean sharedDb = prepareCalculations && environment.matchesProfiles("benchmark-job2-shared-db");
		String targets = "public.settlement_targets";
		if (sharedDb) {
			jdbcTemplate.execute("SET LOCAL work_mem = '64MB'");
		} else if (prepareCalculations) {
			jdbcTemplate.execute("""
				CREATE TEMP TABLE benchmark_seed_targets (LIKE public.settlement_targets) ON COMMIT DROP
				""");
			targets = "pg_temp.benchmark_seed_targets";
		}
		jdbcTemplate.execute(readScript("settlement-seed.sql").replace("benchmark_seed_target_rows", targets));
		if (prepareHistory || prepareCalculations) {
			jdbcTemplate.execute(readScript("settlement-seed-calculations.sql").replace("benchmark_seed_target_rows", targets));
			jdbcTemplate.execute(readScript("settlement-job1-history.sql"));
		}
		if (sharedDb) {
			jdbcTemplate.execute(readScript("settlement-job2-shared-db-fixtures.sql"));
		}
	}

	private String readScript(String name) throws IOException {
		return new ClassPathResource("benchmark/" + name).getContentAsString(StandardCharsets.UTF_8);
	}
}
