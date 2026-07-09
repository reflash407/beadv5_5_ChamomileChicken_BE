package jabaclass.settlement.infrastructure.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import jabaclass.settlement.application.service.SettlementTargetService;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.settlement.SettlementTarget;
import jabaclass.settlement.domain.repository.SettlementTargetRepository;
import jabaclass.settlement.infrastructure.kafka.dto.SettlementPaymentCompletedEvent;
import jabaclass.settlement.infrastructure.kafka.dto.SettlementRefundCompletedEvent;

class SettlementTargetEventHandlerTest {
	@Test
	void refundWithoutBusinessKeyUsesOrderCancellationId() {
		SettlementTargetRepository repository = mock(SettlementTargetRepository.class);
		SettlementTargetEventHandler handler = new SettlementTargetEventHandler(
			new SettlementTargetService(repository)
		);
		UUID paymentId = UUID.randomUUID();
		UUID refundId = UUID.randomUUID();
		UUID cancellationId = UUID.randomUUID();
		SettlementRefundCompletedEvent event = new SettlementRefundCompletedEvent(
			UUID.randomUUID(), UUID.randomUUID(), paymentId, refundId,
			UUID.randomUUID(), UUID.randomUUID(), BigDecimal.TEN,
			LocalDateTime.of(2026, 3, 1, 1, 0), cancellationId, null, 1
		);

		handler.handleRefundCompleted(event);

		ArgumentCaptor<SettlementTarget> target = ArgumentCaptor.forClass(SettlementTarget.class);
		verify(repository).saveAndFlush(target.capture());
		assertThat(target.getValue().getSourceOperationId()).isEqualTo("REFUND:" + cancellationId);
		assertThat(target.getValue().getPaymentId()).isEqualTo(paymentId);
		assertThat(target.getValue().getRefundId()).isEqualTo(refundId);
		assertThat(target.getValue().getOrderCancellationId()).isEqualTo(cancellationId);
	}

	@Test
	void refundEventWithoutOrderCancellationIdIsRejectedBeforeInsert() {
		SettlementTargetRepository repository = mock(SettlementTargetRepository.class);
		SettlementTargetEventHandler handler = new SettlementTargetEventHandler(
			new SettlementTargetService(repository)
		);
		SettlementRefundCompletedEvent event = new SettlementRefundCompletedEvent(
			UUID.randomUUID(),
			UUID.randomUUID(),
			UUID.randomUUID(),
			UUID.randomUUID(),
			UUID.randomUUID(),
			UUID.randomUUID(),
			BigDecimal.TEN,
			LocalDateTime.of(2026, 3, 1, 1, 0),
			null,
			"REFUND:" + UUID.randomUUID(),
			1
		);

		assertThatThrownBy(() -> handler.handleRefundCompleted(event))
			.isInstanceOfSatisfying(BusinessException.class,
				error -> assertThat(error.getErrorCode()).isEqualTo(SettlementErrorCode.REFUND_TRACKING_ID_MISSING));
		verify(repository, never()).saveAndFlush(any());
	}

	@Test
	void businessKeyDuplicatesAreValidatedAndNotInserted() {
		SettlementTargetRepository repo = mock(SettlementTargetRepository.class);
		UUID order = UUID.randomUUID(),
			payment = UUID.randomUUID(),
			seller = UUID.randomUUID(),
			product = UUID.randomUUID();
		LocalDateTime at = LocalDateTime.of(
			2026,
			3,
			1,
			1,
			0
		);
		SettlementTarget old =
			SettlementTarget.forPayment(
				UUID.randomUUID(),
				"2026-03",
				seller,
				order,
				payment,
				product,
				new BigDecimal("9000"),
				at
			);
		when(repo.findBySourceOperationId("SALE:" + order)).thenReturn(Optional.of(old));
		SettlementTargetEventHandler handler = new SettlementTargetEventHandler(new SettlementTargetService(repo));
		handler.handlePaymentCompleted(
			new SettlementPaymentCompletedEvent(
				UUID.randomUUID(),
				order,
				payment,
				seller,
				product,
				new BigDecimal("9000"),
				at
			));
		verify(repo, never()).saveAndFlush(any());
		assertThatThrownBy(
			() ->
				handler.handlePaymentCompleted(
					new SettlementPaymentCompletedEvent(
						UUID.randomUUID(),
						order,
						payment,
						seller,
						product,
						new BigDecimal("8000"),
						at
					)))
			.isInstanceOfSatisfying(BusinessException.class,
				error -> assertThat(error.getErrorCode()).isEqualTo(SettlementErrorCode.SETTLEMENT_SOURCE_CONFLICT));
	}
}
