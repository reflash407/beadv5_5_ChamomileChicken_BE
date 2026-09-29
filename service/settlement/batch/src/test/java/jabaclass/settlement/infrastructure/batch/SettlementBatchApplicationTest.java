package jabaclass.settlement.infrastructure.batch;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.batch.core.job.Job;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.util.ClassUtils;

import jabaclass.settlement.SettlementBatchApplication;
import jabaclass.settlement.infrastructure.batch.config.PayoutJobConfig;
import jabaclass.settlement.infrastructure.batch.config.SettlementTimeBasedCalculationJobConfig;
import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchCommand;

@SpringBootTest(classes = SettlementBatchApplication.class)
@ActiveProfiles("test")
class SettlementBatchApplicationTest {

	@Autowired
	private ApplicationContext context;

	@Test
	void loadsTheJobsWithoutStartingApiOrKafkaComponents() {
		assertThat(context.getBeansOfType(Job.class)).containsOnlyKeys(
			"settlementCalculateJob", SettlementTimeBasedCalculationJobConfig.DAILY_JOB,
			SettlementTimeBasedCalculationJobConfig.RECALCULATE_JOB, SettlementTimeBasedCalculationJobConfig.ADJUSTMENT_JOB,
			"settlementAggregationJob", PayoutJobConfig.DISPATCH_JOB,
			PayoutJobConfig.PARALLEL_DISPATCH_JOB, PayoutJobConfig.RECOVERY_JOB, PayoutJobConfig.AUDIT_JOB);
		assertThat(context.getBeansOfType(SettlementBatchCommand.class)).hasSize(1);
		assertThat(ClassUtils.isPresent("org.springframework.web.servlet.DispatcherServlet", context.getClassLoader()))
			.isFalse();
		assertThat(ClassUtils.isPresent("org.springframework.kafka.core.KafkaTemplate", context.getClassLoader()))
			.isFalse();
	}
}
