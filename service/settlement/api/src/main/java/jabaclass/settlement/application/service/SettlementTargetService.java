package jabaclass.settlement.application.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.application.dto.SettlementPaymentSource;
import jabaclass.settlement.application.dto.SettlementRefundSource;
import jabaclass.settlement.domain.model.settlement.SettlementTarget;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.domain.repository.SettlementTargetRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional
public class SettlementTargetService {

	private final SettlementTargetRepository settlementTargetRepository;

	public void registerPayment(SettlementPaymentSource source) {
		if (source.quantity() <= 0) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_TARGET, "매출 수량은 양수여야 합니다.");
		}

		SettlementPaymentSnapshot snapshot = SettlementPaymentSnapshot.from(source);
		String operation = source.sourceOperationId() == null ? "SALE:" + source.orderId() : source.sourceOperationId();
		Optional<SettlementTarget> duplicate = findDuplicate(
			source.eventId(),
			operation,
			source.orderId(),
			source.paymentId(),
			null,
			source.sellerId(),
			source.productId(),
			source.settlementBaseAmount(),
			SettlementTargetType.PAYMENT,
			source.occurredAt()
		);
		if (duplicate.isPresent()) {
			snapshot.requireSameAs(duplicate.get());
			return;
		}
		snapshot.validate(source.settlementBaseAmount());

		String month = businessMonth(source.occurredAt());
		SettlementTarget target =
			SettlementTarget.forPayment(
				source.eventId(),
				month,
				source.sellerId(),
				source.orderId(),
				source.paymentId(),
				source.productId(),
				source.settlementBaseAmount(),
				source.occurredAt()
			);
		target.source(
			operation,
			null,
			snapshot.original(),
			snapshot.sellerDiscount(),
			snapshot.platformDiscount(),
			snapshot.quantity()
		);
		settlementTargetRepository.saveAndFlush(target);
	}

	public void registerRefund(SettlementRefundSource source) {
		if (source.orderCancellationId() == null || source.paymentId() == null || source.refundId() == null) {
			throw new BusinessException(SettlementErrorCode.REFUND_TRACKING_ID_MISSING);
		}
		String operation = refundOperationId(source);
		if (source.settlementBaseAmount() == null || source.settlementBaseAmount().signum() < 0) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_AMOUNT, "환불 이벤트는 양수 또는 0원");
		}

		Optional<SettlementTarget> duplicate = findDuplicate(
			source.eventId(),
			operation,
			source.orderId(),
			source.paymentId(),
			source.refundId(),
			source.sellerId(),
			source.productId(),
			source.settlementBaseAmount().negate(),
			SettlementTargetType.REFUND,
			source.occurredAt()
		);
		if (duplicate.isPresent()) {
			SettlementTarget old = duplicate.get();
			if (old.getQuantity() != source.quantity()
				|| !Objects.equals(old.getOrderCancellationId(), source.orderCancellationId())) {
				throw new BusinessException(SettlementErrorCode.SETTLEMENT_SOURCE_CONFLICT, "취소 수량 또는 취소 ID 불일치");
			}

			return;
		}

		String month = businessMonth(source.occurredAt());
		SettlementTarget target =
			SettlementTarget.forRefund(
				source.eventId(),
				month,
				source.sellerId(),
				source.orderId(),
				source.paymentId(),
				source.refundId(),
				source.productId(),
				source.settlementBaseAmount(),
				source.occurredAt()
			);
		if (source.quantity() <= 0) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_TARGET, "취소 수량은 양수여야 합니다.");
		}

		target.source(
			operation,
			source.orderCancellationId(),
			null,
			null,
			null,
			source.quantity()
		);
		settlementTargetRepository.saveAndFlush(target);
	}

	private String refundOperationId(SettlementRefundSource source) {
		if (source.sourceOperationId() != null) {
			return source.sourceOperationId();
		}

		String cancellationKey = "REFUND:" + source.orderCancellationId();
		if (source.orderCancellationId().equals(source.refundId())) {
			return cancellationKey;
		}

		// 업무 키가 생략된 과거 이벤트로 적재한 원천도 동일 취소의 재전달이면 재사용한다.
		String legacyKey = "REFUND:" + source.refundId();
		return settlementTargetRepository.findBySourceOperationId(legacyKey)
			.filter(target -> source.orderCancellationId().equals(target.getOrderCancellationId()))
			.map(SettlementTarget::getSourceOperationId)
			.orElse(cancellationKey);
	}

	private String businessMonth(LocalDateTime at) {
		if (at == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SETTLEMENT_TARGET, "업무 발생시각 필수");
		}

		return YearMonth.from(
				at.atOffset(ZoneOffset.UTC).atZoneSameInstant(ZoneId.of("Asia/Seoul")))
			.toString();
	}

	private Optional<SettlementTarget> findDuplicate(
		UUID event,
		String operation,
		UUID order,
		UUID payment,
		UUID refund,
		UUID seller,
		UUID product,
		BigDecimal amount,
		SettlementTargetType type,
		LocalDateTime occurredAt
	) {
		Optional<SettlementTarget> old =
			settlementTargetRepository.findBySourceOperationId(operation)
				.or(() -> settlementTargetRepository.findBySourceEventId(event));
		if (old.isEmpty()) {
			return Optional.empty();
		}

		SettlementTarget target = old.get();
		if (!Objects.equals(target.getOrderId(), order)
			|| !Objects.equals(target.getPaymentId(), payment)
			|| !Objects.equals(target.getRefundId(), refund)
			|| !Objects.equals(target.getSellerId(), seller)
			|| !Objects.equals(target.getProductId(), product)
			|| !Objects.equals(target.getOccurredAt(), occurredAt)
			|| (target.getSourceOperationId() != null && !target.getSourceOperationId().equals(operation))
			|| target.getTargetType() != type
			|| amount == null
			|| target.getSettlementBaseAmount().compareTo(amount) != 0) {
			throw new BusinessException(SettlementErrorCode.SETTLEMENT_SOURCE_CONFLICT);
		}

		return old;
	}
}
