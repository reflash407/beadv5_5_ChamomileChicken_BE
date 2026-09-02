package jabaclass.tosspayoutmock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class TossPayoutMockApplication {

	public static void main(String[] args) {
		SpringApplication.run(TossPayoutMockApplication.class, args);
	}
}
