package jabaclass.user.deposit.application.service;

import jabaclass.user.deposit.application.usecase.DepositHoldUseCase;
import jabaclass.user.deposit.domain.*;
import jabaclass.user.deposit.domain.repository.*;
import jabaclass.user.deposit.presentation.dto.request.DepositHoldRequestDto;
import jabaclass.user.deposit.presentation.dto.response.DepositHoldResponseDto;
import jabaclass.user.user.domain.model.User;
import jabaclass.user.user.domain.repository.UserRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional
public class DepositHoldService implements DepositHoldUseCase {
    private final UserRepository users;
    private final DepositHoldRepository holds;
    private final DepositHistoryRepository histories;

    private User lock(DepositHoldRequestDto q) {
        if (q.orderId() == null
                || q.userId() == null
                || q.amount() == null
                || q.amount().signum() < 0
                || q.amount().scale() > 2
                || q.paymentDeadline() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "올바른 예치금 작업이 필요합니다.");
        return users.findByIdWithLock(q.userId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private void verify(DepositHold h, DepositHoldRequestDto q, boolean compareAmount) {
        if (!h.getUserId().equals(q.userId())
                || (compareAmount && h.getAmount().compareTo(q.amount()) != 0))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "같은 예치금 작업의 내용이 다릅니다.");
    }

    private DepositHold required(DepositHoldRequestDto q, boolean compareAmount) {
        var h =
                holds.findById(q.orderId())
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        verify(h, q, compareAmount);
        return h;
    }

    public DepositHoldResponseDto hold(DepositHoldRequestDto q) {
        User u = lock(q);
        var old = holds.findById(q.orderId());
        if (old.isPresent()) {
            var h = old.get();
            verify(h, q, true);
            if (h.getStatus() == DepositHold.Status.RELEASED
                    || h.getStatus() == DepositHold.Status.REFUNDED)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "해제된 보류는 다시 사용할 수 없습니다.");
            return DepositHoldResponseDto.from(h);
        }
        if (!Instant.now().isBefore(q.paymentDeadline()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "보류 마감 경과");
        u.deductDeposit(q.amount());
        return DepositHoldResponseDto.from(
                holds.save(
                        DepositHold.create(
                                q.orderId(),
                                q.userId(),
                                q.amount(),
                                q.paymentDeadline(),
                                DepositHold.Status.HELD)));
    }

    public DepositHoldResponseDto capture(DepositHoldRequestDto q) {
        User u = lock(q);
        var h = required(q, true);
        if (h.getStatus() == DepositHold.Status.CAPTURED
                || h.getStatus() == DepositHold.Status.REFUNDED) return DepositHoldResponseDto.from(h);
        if (h.getStatus() != DepositHold.Status.HELD)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "보류 상태가 아닙니다.");
        h.capture();
        histories.save(
                DepositHistory.forOrder(
                        u, h.getId(), h.getId(), h.getAmount(), DepositType.PAYMENT));
        return DepositHoldResponseDto.from(holds.save(h));
    }

    public DepositHoldResponseDto release(DepositHoldRequestDto q) {
        User u = lock(q);
        var old = holds.findById(q.orderId());
        if (old.isEmpty())
            return DepositHoldResponseDto.from(
                    holds.save(
                            DepositHold.create(
                                    q.orderId(),
                                    q.userId(),
                                    q.amount(),
                                    q.paymentDeadline(),
                                    DepositHold.Status.RELEASED)));
        var h = old.get();
        verify(h, q, true);
        if (h.getStatus() == DepositHold.Status.RELEASED) return DepositHoldResponseDto.from(h);
        if (h.getStatus() != DepositHold.Status.HELD)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "확정 사용은 환불 작업으로 반환해야 합니다.");
        u.chargeDeposit(h.getAmount());
        h.release();
        return DepositHoldResponseDto.from(holds.save(h));
    }

    public DepositHoldResponseDto refund(DepositHoldRequestDto q) {
        User u = lock(q);
        var h = required(q, false);
        if (q.cancellationId() == null || q.amount().compareTo(h.getAmount()) > 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "원사용액을 초과하는 환불");
        if (h.getStatus() == DepositHold.Status.REFUNDED) {
            if (!q.cancellationId().equals(h.getRefundOperationId())
                    || q.amount().compareTo(h.getRefundedAmount()) != 0)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "환불 작업 불일치");
            return DepositHoldResponseDto.from(h);
        }
        // 결제 성공 처리보다 환불 이벤트가 먼저 도착해도 원사용·환불 이력을 함께 남긴다.
        // HELD 시점에 이미 차감했으므로 이 과정에서 추가 차감하지 않는다.
        if (h.getStatus() == DepositHold.Status.HELD) {
            h.capture();
            histories.save(
                    DepositHistory.forOrder(
                            u, h.getId(), h.getId(), h.getAmount(), DepositType.PAYMENT));
        }
        if (h.getStatus() != DepositHold.Status.CAPTURED)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "확정 사용만 환불할 수 있습니다.");
        u.chargeDeposit(q.amount());
        h.refund(q.cancellationId(), q.amount());
        histories.save(
                DepositHistory.forOrder(
                        u, h.getId(), q.cancellationId(), q.amount(), DepositType.REFUND));
        return DepositHoldResponseDto.from(holds.save(h));
    }

    @Transactional(readOnly = true)
    public DepositHoldResponseDto get(UUID id) {
        return DepositHoldResponseDto.from(
                holds.findById(id)
                        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
    }
}
