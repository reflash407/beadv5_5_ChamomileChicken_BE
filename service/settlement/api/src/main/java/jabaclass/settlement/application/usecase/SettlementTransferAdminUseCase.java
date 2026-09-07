package jabaclass.settlement.application.usecase;

import java.util.UUID;

import org.springframework.data.domain.Page;

import jabaclass.settlement.application.dto.SettlementTransferAttemptResponse;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;

public interface SettlementTransferAdminUseCase {
	Page<SettlementTransferAttemptResponse> attempts(UUID settlementId, int page, int size);

	SettlementStatus status(UUID settlementId);

	void prepareFailedRetry(UUID settlementId);
}
