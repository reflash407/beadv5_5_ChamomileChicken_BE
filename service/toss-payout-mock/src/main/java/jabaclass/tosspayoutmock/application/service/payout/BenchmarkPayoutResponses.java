package jabaclass.tosspayoutmock.application.service.payout;

import java.util.function.Supplier;

public interface BenchmarkPayoutResponses {

	String respond(String key, String payload, boolean delayed, Supplier<String> newResponse) throws InterruptedException;
}
