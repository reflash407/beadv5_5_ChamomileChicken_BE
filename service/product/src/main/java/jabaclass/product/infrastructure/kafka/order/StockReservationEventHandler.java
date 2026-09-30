package jabaclass.product.infrastructure.kafka.order;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.product.application.exception.ProductErrorCode;
import jabaclass.product.common.exception.BusinessException;
import jabaclass.product.common.exception.BusinessException;
import jabaclass.product.application.exception.ProductErrorCode;
import jabaclass.product.application.usecase.StockReservationUseCase;
import jabaclass.product.infrastructure.idempotency.ProcessedEvent;
import jabaclass.product.infrastructure.idempotency.ProcessedEventRepository;
import lombok.RequiredArgsConstructor;

/** 주문 결과를 Product의 예약 원거래에 반영한다. Order로 완료 응답을 보내지 않는다. */
@Component
@RequiredArgsConstructor
public class StockReservationEventHandler {

	private final StockReservationUseCase reservations;
	private final ProcessedEventRepository processed;

	@Transactional
	public void handle(String eventType, StockReservationEvent event) {
		if (event.eventId() == null) {
			throw new BusinessException(ProductErrorCode.STOCK_EVENT_INVALID);
		}
		if (processed.existsById(event.eventId())) {
			return;
		}
		switch (eventType) {
			case "ORDER_STOCK_CONFIRM_REQUESTED" -> reservations.confirm(event.toRequest());
			case "ORDER_STOCK_RELEASE_REQUESTED" -> reservations.release(event.toRequest());
			case "ORDER_STOCK_REFUND_REQUESTED" -> {
				if (event.cancellationId() == null) {
					throw new BusinessException(ProductErrorCode.STOCK_EVENT_INVALID);
				}
				reservations.refund(event.toRequest());
			}
			default -> throw new BusinessException(ProductErrorCode.STOCK_EVENT_INVALID);
		}
		processed.save(ProcessedEvent.of(event.eventId()));
	}
}
