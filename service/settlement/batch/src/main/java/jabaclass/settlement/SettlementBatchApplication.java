package jabaclass.settlement;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;

import jabaclass.settlement.infrastructure.batch.launcher.SettlementBatchCommand;

@SpringBootApplication
public class SettlementBatchApplication {

	public static void main(String[] args) {
		int exitCode;
		try (ConfigurableApplicationContext context = SpringApplication.run(SettlementBatchApplication.class, args)) {
			exitCode = context.getBean(SettlementBatchCommand.class).run();
		}
		System.exit(exitCode);
	}
}
