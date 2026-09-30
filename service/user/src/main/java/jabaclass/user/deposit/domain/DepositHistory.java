package jabaclass.user.deposit.domain;

import jabaclass.user.common.model.BaseEntity;
import jabaclass.user.user.domain.model.User;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import lombok.Getter;

import java.math.BigDecimal;
import java.util.UUID;

@Getter
@Entity
@Table(name = "deposit_histories")
public class DepositHistory extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(nullable = true)
    private UUID paymentId;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private DepositType type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private DepositStatus status;

    @Column(name = "order_id")
    private UUID orderId;

    @Column(name = "hold_id")
    private UUID holdId;

    @Column(name = "operation_id", unique = true)
    private UUID operationId;

    public static DepositHistory forOrder(
            User user, UUID orderId, UUID operationId, BigDecimal amount, DepositType type) {
        DepositHistory history = of(user, null, amount, type);
        history.orderId = orderId;
        history.holdId = orderId;
        history.operationId = operationId;
        history.updateStatus(DepositStatus.COMPLETED);
        return history;
    }

    protected DepositHistory() {}

    private DepositHistory(
            User user, UUID paymentId, BigDecimal amount, DepositType type, DepositStatus status) {
        this.user = user;
        this.paymentId = paymentId;
        this.amount = amount;
        this.type = type;
        this.status = status;
    }

    public void updateStatus(DepositStatus status) {
        this.status = status;
    }

    public void updatePaymentId(UUID paymentId) {
        this.paymentId = paymentId;
    }

    public static DepositHistory of(
            User user, UUID paymentId, BigDecimal amount, DepositType type) {
        return new DepositHistory(user, paymentId, amount, type, DepositStatus.PENDING);
    }
}
