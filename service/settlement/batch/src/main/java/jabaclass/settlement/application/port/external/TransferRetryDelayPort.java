package jabaclass.settlement.application.port.external;

import java.time.Duration;

public interface TransferRetryDelayPort {
	void pause(Duration duration);
}
