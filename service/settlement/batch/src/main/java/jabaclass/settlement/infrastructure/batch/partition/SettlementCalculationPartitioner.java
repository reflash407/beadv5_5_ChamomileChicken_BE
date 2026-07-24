package jabaclass.settlement.infrastructure.batch.partition;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.batch.core.partition.Partitioner;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.infrastructure.batch.partition.SettlementCalculationRange.Boundary;
import jabaclass.settlement.infrastructure.batch.reader.SettlementCalculationWindow;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class SettlementCalculationPartitioner implements Partitioner {

	private static final String PLAN_KEY = "settlementCalculationPartitionPlan";

	private final SettlementCalculationPartitionPlanner planner;
	private final JobRepository jobRepository;
	private final StepExecution managerExecution;
	private final SettlementCalculationWindow window;
	private final SettlementTargetType targetType;
	private final long rowsPerPartition;
	private final TransactionTemplate planningTransaction;

	public SettlementCalculationPartitioner(
		SettlementCalculationPartitionPlanner planner,
		JobRepository jobRepository,
		PlatformTransactionManager transactionManager,
		StepExecution managerExecution,
		SettlementCalculationWindow window,
		SettlementTargetType targetType,
		long rowsPerPartition
	) {
		if (rowsPerPartition < 1) {
			throw new IllegalArgumentException("rows-per-partition must be positive");
		}
		this.planner = planner;
		this.jobRepository = jobRepository;
		this.managerExecution = managerExecution;
		this.window = window;
		this.targetType = targetType;
		this.rowsPerPartition = rowsPerPartition;
		this.planningTransaction = new TransactionTemplate(transactionManager);
		this.planningTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
		this.planningTransaction.setReadOnly(true);
	}

	@Override
	public Map<String, ExecutionContext> partition(int gridSize) {
		ExecutionContext managerContext = managerExecution.getExecutionContext();
		Plan plan = managerContext.get(PLAN_KEY, Plan.class);
		if (plan == null) {
			plan = planningTransaction.execute(status -> planner.plan(window, targetType, rowsPerPartition));
			managerContext.put(PLAN_KEY, plan);
			jobRepository.updateExecutionContext(managerExecution);
		}

		log.info("Settlement calculation partitions. type={} candidates={} partitions={}",
			targetType, plan.candidateCount(), plan.boundaries().size() + 1);
		Map<String, ExecutionContext> partitions = new LinkedHashMap<>();
		Boundary start = null;
		for (Boundary end : plan.boundaries()) {
			addPartition(partitions, start, end);
			start = end;
		}
		addPartition(partitions, start, null);
		return partitions;
	}

	private void addPartition(Map<String, ExecutionContext> partitions, Boundary start, Boundary end) {
		ExecutionContext context = new ExecutionContext();
		context.put(SettlementCalculationRange.CONTEXT_KEY, new SettlementCalculationRange(start, end));
		partitions.put("partition" + partitions.size(), context);
	}

	record Plan(long candidateCount, List<Boundary> boundaries) implements Serializable {
		Plan {
			boundaries = List.copyOf(boundaries);
		}
	}
}
