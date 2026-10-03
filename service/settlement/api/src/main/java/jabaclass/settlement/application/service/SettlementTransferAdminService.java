package jabaclass.settlement.application.service;

import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.application.dto.SettlementTransferAttemptResponse;
import jabaclass.settlement.application.usecase.SettlementTransferAdminUseCase;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.payout.PayoutItem;
import jabaclass.settlement.domain.model.settlement.Settlement;
import jabaclass.settlement.domain.model.settlement.SettlementStatus;
import jabaclass.settlement.domain.repository.PayoutRepository;
import jabaclass.settlement.domain.repository.SettlementRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class SettlementTransferAdminService implements SettlementTransferAdminUseCase {

	private final SettlementRepository settlementRepository;
	private final PayoutRepository payouts;

	@Override
	public Page<SettlementTransferAttemptResponse> attempts(UUID id, int page, int size) {
		settlementRepository.findById(id)
			.orElseThrow(() -> new BusinessException(SettlementErrorCode.SETTLEMENT_NOT_FOUND));

		return payouts.attempts(id, PageRequest.of(Math.max(0, page), Math.min(100, Math.max(1, size))))
			.map(SettlementTransferAttemptResponse::from);
	}

	@Override
	public SettlementStatus status(UUID id) {
		return settlementRepository.findById(id)
			.orElseThrow(() -> new BusinessException(SettlementErrorCode.SETTLEMENT_NOT_FOUND))
			.getStatus();
	}

	@Override
	@Transactional
	public void prepareFailedRetry(UUID id) {
		Settlement settlement = settlementRepository.lock(id)
			.orElseThrow(() -> new BusinessException(SettlementErrorCode.SETTLEMENT_NOT_FOUND));
		if (settlement.getStatus() == SettlementStatus.CREATED) {
			return;
		}
		PayoutItem latest = payouts.latest(id);
		if (latest == null || !latest.getStatus().allowsRetry()
			|| !latest.getId().equals(settlement.getTransferOperationId())
			|| payouts.isBatchUnderReview(latest.getBatchId())) {
			throw new BusinessException(SettlementErrorCode.SETTLEMENT_TRANSFER_RETRY_NOT_ALLOWED);
		}
		settlement.prepareFailedRetry();
		latest.approveRetry();
	}
}
