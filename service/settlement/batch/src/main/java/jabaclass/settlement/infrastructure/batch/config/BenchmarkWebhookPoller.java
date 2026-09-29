package jabaclass.settlement.infrastructure.batch.config;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import jabaclass.settlement.application.service.payout.PayoutWebhookWorker;
import lombok.RequiredArgsConstructor;

/** Drives the ordinary inbox worker in a dedicated benchmark process until Compose stops it. */
@Component
@Profile("dev & benchmark-job2-inbox-worker")
@RequiredArgsConstructor
public class BenchmarkWebhookPoller implements ApplicationRunner {

	private final PayoutWebhookWorker worker;

	@Override
	public void run(ApplicationArguments arguments) throws InterruptedException {
		while (!Thread.currentThread().isInterrupted()) {
			worker.process();
			Thread.sleep(250);
		}
	}
}
