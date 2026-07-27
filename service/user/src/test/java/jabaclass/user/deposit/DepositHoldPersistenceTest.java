package jabaclass.user.deposit;

import static org.assertj.core.api.Assertions.*;

import jabaclass.user.deposit.application.service.DepositHoldService;
import jabaclass.user.deposit.infrastructure.kafka.*;
import jabaclass.user.deposit.infrastructure.idempotency.ProcessedEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import jabaclass.user.deposit.domain.DepositHold;
import jabaclass.user.deposit.infrastructure.persistence.*;
import jabaclass.user.deposit.presentation.dto.request.DepositHoldRequestDto;
import jabaclass.user.user.domain.model.*;
import jabaclass.user.user.infrastructure.persistence.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;
import org.springframework.data.jpa.repository.config.*;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;

@SpringBootTest(
        classes = DepositHoldPersistenceTest.App.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:hold-workflow;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
        })
@ActiveProfiles("test")
class DepositHoldPersistenceTest {
    @Configuration
    @EnableAutoConfiguration
    @EnableJpaAuditing
    @EntityScan(
            basePackages = {"jabaclass.user.user.domain.model", "jabaclass.user.deposit.domain", "jabaclass.user.deposit.infrastructure.idempotency"})
    @EnableJpaRepositories(
            basePackages = {
                "jabaclass.user.user.infrastructure.persistence",
                "jabaclass.user.deposit.infrastructure.persistence",
                "jabaclass.user.deposit.infrastructure.idempotency"
            })
    @Import({
        UserRepositoryAdapter.class,
        DepositHoldRepositoryAdapter.class,
        DepositHistoryRepositoryAdapter.class,
        DepositHoldService.class,
        DepositHoldEventHandler.class
    })
    static class App {}

    @Autowired UserJpaRepository users;
    @Autowired DepositHoldJpaRepository holds;
    @Autowired DepositHistoryJpaRepository histories;
    @Autowired DepositHoldService service;
    @Autowired DepositHoldEventHandler eventHandler;
    @Autowired ProcessedEventRepository processed;
    UUID user;

    @BeforeEach
    void setup() {
        processed.deleteAllInBatch();
        histories.deleteAllInBatch();
        holds.deleteAllInBatch();
        users.deleteAllInBatch();
        user =
                users.saveAndFlush(
                                User.builder()
                                        .name("테스트")
                                        .email(UUID.randomUUID() + "@test.local")
                                        .role(UserRole.USER)
                                        .socialType(SocialType.GOOGLE)
                                        .deposit(new BigDecimal("10000"))
                                        .build())
                        .getId();
    }

    DepositHoldRequestDto request(UUID order, String amount, UUID cancel) {
        return new DepositHoldRequestDto(
                order, user, new BigDecimal(amount), Instant.now().plusSeconds(600), cancel);
    }

    @Test
    void retriesCaptureAndRefundWithoutDoubleDebit() {
        UUID order = UUID.randomUUID(), cancel = UUID.randomUUID();
        var q = request(order, "7000", null);
        service.hold(q);
        service.hold(q);
        service.capture(q);
        service.capture(q);
        assertThat(users.findById(user).orElseThrow().getDeposit()).isEqualByComparingTo("3000");
        assertThat(histories.count()).isEqualTo(1);
        service.refund(request(order, "5600", cancel));
        service.refund(request(order, "5600", cancel));
        assertThat(users.findById(user).orElseThrow().getDeposit()).isEqualByComparingTo("8600");
        assertThat(histories.count()).isEqualTo(2);
        assertThat(histories.findAll())
                .allSatisfy(h -> assertThat(h.getOrderId()).isEqualTo(order));
    }

    @Test
    void releaseBeforeHoldLeavesTombstone() {
        var q = request(UUID.randomUUID(), "7000", null);
        service.release(q);
        assertThatThrownBy(() -> service.hold(q))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(users.findById(user).orElseThrow().getDeposit()).isEqualByComparingTo("10000");
        assertThat(holds.findById(q.orderId()).orElseThrow().getStatus())
                .isEqualTo(DepositHold.Status.RELEASED);
    }

    @Test
    void competingOrdersCannotOverdrawSameUser() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Callable<Boolean> task =
                    () -> {
                        start.await();
                        try {
                            service.hold(request(UUID.randomUUID(), "7000", null));
                            return true;
                        } catch (RuntimeException e) {
                            return false;
                        }
                    };
            Future<Boolean> a = executor.submit(task), b = executor.submit(task);
            start.countDown();
            assertThat(
                            (a.get(10, TimeUnit.SECONDS) ? 1 : 0)
                                    + (b.get(10, TimeUnit.SECONDS) ? 1 : 0))
                    .isEqualTo(1);
            assertThat(users.findById(user).orElseThrow().getDeposit())
                    .isEqualByComparingTo("3000");
            assertThat(holds.count()).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void refundCannotExceedCapturedAmount() {
        UUID order = UUID.randomUUID();
        var q = request(order, "7000", null);
        service.hold(q);
        service.capture(q);
        assertThatThrownBy(() -> service.refund(request(order, "7001", UUID.randomUUID())))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(users.findById(user).orElseThrow().getDeposit()).isEqualByComparingTo("3000");
    }

    @Test
    void orderCaptureEventOnlyChangesHoldStateAndRefundEventCreditsOnce() throws Exception {
        UUID order = UUID.randomUUID(), cancel = UUID.randomUUID(), event = UUID.randomUUID();
        var hold = request(order, "7000", null);
        service.hold(hold);
        consume("ORDER_DEPOSIT_CAPTURE_REQUESTED", hold, event);
        consume("ORDER_DEPOSIT_CAPTURE_REQUESTED", hold, event);
        consume("ORDER_DEPOSIT_CAPTURE_REQUESTED", hold, UUID.randomUUID());
        assertThat(users.findById(user).orElseThrow().getDeposit()).isEqualByComparingTo("3000");
        assertThat(histories.count()).isEqualTo(1);
        assertThat(processed.existsById(event)).isTrue();
        var refund = request(order, "5600", cancel);
        consume("ORDER_DEPOSIT_RETURN_REQUESTED", refund, UUID.randomUUID());
        consume("ORDER_DEPOSIT_RETURN_REQUESTED", refund, UUID.randomUUID());
        assertThat(users.findById(user).orElseThrow().getDeposit()).isEqualByComparingTo("8600");
        assertThat(histories.count()).isEqualTo(2);
    }

    @Test
    void refundBeforeCaptureRecordsBothEntriesAndLateCaptureDoesNotDebitAgain() throws Exception {
        UUID order = UUID.randomUUID();
        var hold = request(order, "7000", null);
        service.hold(hold);
        consume("ORDER_DEPOSIT_RETURN_REQUESTED", request(order, "5600", UUID.randomUUID()), UUID.randomUUID());
        consume("ORDER_DEPOSIT_CAPTURE_REQUESTED", hold, UUID.randomUUID());
        assertThat(holds.findById(order).orElseThrow().getStatus()).isEqualTo(DepositHold.Status.REFUNDED);
        assertThat(users.findById(user).orElseThrow().getDeposit()).isEqualByComparingTo("8600");
        assertThat(histories.count()).isEqualTo(2);
    }

    @Test
    void invalidRefundEventRollsBackAndCanBeRetriedWithSameEventId() throws Exception {
        UUID order = UUID.randomUUID(), event = UUID.randomUUID(), cancel = UUID.randomUUID();
        service.hold(request(order, "7000", null));
        assertThatThrownBy(() -> consume("ORDER_DEPOSIT_RETURN_REQUESTED", request(order, "7001", cancel), event))
                .isInstanceOf(RuntimeException.class);
        assertThat(processed.existsById(event)).isFalse();
        assertThat(holds.findById(order).orElseThrow().getStatus()).isEqualTo(DepositHold.Status.HELD);
        assertThat(histories.count()).isZero();
        consume("ORDER_DEPOSIT_RETURN_REQUESTED", request(order, "5600", cancel), event);
        assertThat(processed.existsById(event)).isTrue();
        assertThat(users.findById(user).orElseThrow().getDeposit()).isEqualByComparingTo("8600");
    }

    @Test
    void releaseEventsReturnHeldPointsOnlyOnce() throws Exception {
        var hold = request(UUID.randomUUID(), "7000", null);
        service.hold(hold);
        consume("ORDER_DEPOSIT_RELEASE_REQUESTED", hold, UUID.randomUUID());
        consume("ORDER_DEPOSIT_RELEASE_REQUESTED", hold, UUID.randomUUID());
        assertThat(users.findById(user).orElseThrow().getDeposit()).isEqualByComparingTo("10000");
        assertThat(holds.findById(hold.orderId()).orElseThrow().getStatus()).isEqualTo(DepositHold.Status.RELEASED);
    }

    private void consume(String type, DepositHoldRequestDto q, UUID eventId) throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var event = new DepositHoldEvent(eventId, q.orderId(), q.userId(), q.amount(), q.paymentDeadline(), q.cancellationId());
        var record = new ConsumerRecord<String, String>("order.events", 0, 0, q.orderId().toString(), mapper.writeValueAsString(event));
        record.headers().add("eventType", type.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        new OrderEventsConsumer(org.mockito.Mockito.mock(jabaclass.user.deposit.application.usecase.DepositUseCase.class), mapper, eventHandler).consume(record);
    }
}
