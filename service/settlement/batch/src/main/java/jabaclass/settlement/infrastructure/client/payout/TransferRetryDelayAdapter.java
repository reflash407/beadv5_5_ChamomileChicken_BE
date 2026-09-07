package jabaclass.settlement.infrastructure.client.payout;

import java.time.Duration;

import org.springframework.stereotype.Component;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.application.exception.SettlementBatchErrorCode;
import jabaclass.settlement.application.port.external.TransferRetryDelayPort;

/** 송금 재시도 정책이 정한 시간만큼 실제 실행을 지연한다. */
@Component
public class TransferRetryDelayAdapter implements TransferRetryDelayPort {

	@Override
	public void pause(Duration duration) {
		try {
			Thread.sleep(duration);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new BusinessException(SettlementBatchErrorCode.TRANSFER_RETRY_INTERRUPTED, exception);
		}
	}
}
