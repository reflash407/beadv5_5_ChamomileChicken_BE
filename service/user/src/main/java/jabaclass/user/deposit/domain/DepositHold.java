package jabaclass.user.deposit.domain;

import jakarta.persistence.*;

import lombok.Getter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** 주문별 예치금 원거래. id=orderId. User.deposit은 이 보류를 제외한 사용 가능액이다. */
@Entity
@Table(name = "deposit_holds")
@Getter
public class DepositHold {
    public enum Status {
        /** 가용 잔액에서 차감했고 사용은 미확정. */
        HELD,
        /** 사용 원장을 기록한 상태. 재차감하지 않는다. */
        CAPTURED,
        /** 미결제 해제 또는 선행 해제 흔적. */
        RELEASED,
        /** 정책상 환불 작업 완료. 전액 반환을 뜻하지 않는다. */
        REFUNDED
    }

    @Id private UUID id;

    @Column(nullable = false)
    private UUID userId;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false)
    private Instant paymentDeadline;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    private Instant capturedAt;
    private Instant releasedAt;

    @Column(unique = true)
    private UUID refundOperationId;

    @Column(precision = 19, scale = 2)
    private BigDecimal refundedAmount;

    @org.hibernate.annotations.CreationTimestamp private java.time.Instant createdAt;
    @org.hibernate.annotations.UpdateTimestamp private java.time.Instant updatedAt;
    @Version private Long version;

    protected DepositHold() {}

    public static DepositHold create(
            UUID orderId, UUID userId, BigDecimal amount, Instant deadline, Status status) {
        DepositHold h = new DepositHold();
        h.id = orderId;
        h.userId = userId;
        h.amount = amount;
        h.paymentDeadline = deadline;
        h.status = status;
        return h;
    }

    public void capture() {
        status = Status.CAPTURED;
        capturedAt = Instant.now();
    }

    public void release() {
        status = Status.RELEASED;
        releasedAt = Instant.now();
    }

    public void refund(UUID operationId, BigDecimal amount) {
        status = Status.REFUNDED;
        refundOperationId = operationId;
        refundedAmount = amount;
    }
}
