package jabaclass.settlement.infrastructure.batch.lock;

import java.util.function.Supplier;

import javax.sql.DataSource;

import org.springframework.batch.core.job.JobExecution;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import jabaclass.settlement.application.exception.SettlementBatchErrorCode;
import jabaclass.settlement.common.error.BusinessException;

@Component
public class SettlementCalculationRunLock {

	private static final String ACQUIRE_LOCK =
		"SELECT pg_try_advisory_xact_lock(hashtextextended('settlement:calculate', 0))";

	private final JdbcTemplate lockJdbc;
	private final TransactionTemplate lockTransaction;

	public SettlementCalculationRunLock(DataSource dataSource) {
		// Use a separate transaction resource so JobRepository and chunk writes use their own connections.
		DataSource lockDataSource = new DelegatingDataSource(dataSource);
		JdbcTransactionManager lockManager = new JdbcTransactionManager(lockDataSource);
		lockManager.setTransactionSynchronization(AbstractPlatformTransactionManager.SYNCHRONIZATION_NEVER);
		this.lockJdbc = new JdbcTemplate(lockDataSource);
		this.lockTransaction = new TransactionTemplate(lockManager);
	}

	public JobExecution runExclusive(Supplier<JobExecution> execution) {
		try {
			return lockTransaction.execute(status -> {
				lockJdbc.execute("SET LOCAL idle_in_transaction_session_timeout = 0");
				if (!Boolean.TRUE.equals(lockJdbc.queryForObject(ACQUIRE_LOCK, Boolean.class))) {
					throw new BusinessException(SettlementBatchErrorCode.SETTLEMENT_BATCH_ALREADY_RUNNING);
				}
				return execution.get();
			});
		} catch (DataAccessException | TransactionException error) {
			throw new BusinessException(SettlementBatchErrorCode.SETTLEMENT_CALCULATE_FAILED, error);
		}
	}
}
