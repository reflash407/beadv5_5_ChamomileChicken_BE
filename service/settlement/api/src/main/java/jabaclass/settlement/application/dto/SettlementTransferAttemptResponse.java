package jabaclass.settlement.application.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import jabaclass.settlement.domain.model.payout.PayoutItem;

/** 관리 조회에는 전체 계좌번호를 노출하지 않는다. */
public record SettlementTransferAttemptResponse(UUID id, UUID settlementId, UUID referenceId, String idempotencyKey,
                                                String type, String status, String externalTransferId, String bankCode,
                                                String maskedAccountNumber, BigDecimal amount,
                                                LocalDateTime requestedAt, LocalDateTime respondedAt,
                                                LocalDateTime completedAt, Integer httpStatus, String errorCode,
                                                String failReason, String responseBody) {
	public static SettlementTransferAttemptResponse from(PayoutItem item) {
		LocalDateTime finalized = item.getFinalizedAt() == null ? null
			: LocalDateTime.ofInstant(item.getFinalizedAt(), ZoneOffset.UTC);
		return new SettlementTransferAttemptResponse(
			item.getId(), item.getSettlementId(), item.getId(), item.getBatchId().toString(),
			"SEND", item.getStatus().name(), item.getProviderPayoutId(), null, null, item.getAmount(),
			null, null, finalized, null, item.getLastErrorCode(), null, null
		);
	}
}
