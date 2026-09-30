package jabaclass.user.deposit.infrastructure.kafka;

import jabaclass.user.deposit.application.usecase.DepositHoldUseCase;
import jabaclass.user.deposit.infrastructure.idempotency.ProcessedEvent;
import jabaclass.user.deposit.infrastructure.idempotency.ProcessedEventRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 포인트 확정·반환은 User의 원거래로 처리한다. 결제 성공 시 잔액을 다시 차감하지 않는다. */
@Component
@RequiredArgsConstructor
public class DepositHoldEventHandler {
    private final DepositHoldUseCase holds;
    private final ProcessedEventRepository processed;

    @Transactional
    public void handle(String eventType, DepositHoldEvent event) {
        if (event.eventId() == null) throw new IllegalArgumentException("eventId가 필요합니다.");
        if (processed.existsById(event.eventId())) return;
        switch (eventType) {
            case "ORDER_DEPOSIT_CAPTURE_REQUESTED" -> holds.capture(event.toRequest());
            case "ORDER_DEPOSIT_RELEASE_REQUESTED" -> holds.release(event.toRequest());
            case "ORDER_DEPOSIT_RETURN_REQUESTED" -> holds.refund(event.toRequest());
            default -> throw new IllegalArgumentException("알 수 없는 포인트 이벤트: " + eventType);
        }
        processed.save(ProcessedEvent.of(event.eventId()));
    }
}
