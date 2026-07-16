package jabaclass.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.fasterxml.jackson.databind.ObjectMapper;

import jabaclass.product.common.exception.BusinessException;
import jabaclass.product.application.exception.ProductErrorCode;
import jabaclass.product.application.service.ProductPricingService;
import jabaclass.product.application.service.StockReservationService;
import jabaclass.product.application.usecase.ProductUseCase;
import jabaclass.product.domain.model.Product;
import jabaclass.product.domain.model.ProductDiscountPolicy;
import jabaclass.product.domain.model.Schedule;
import jabaclass.product.domain.model.status.ProductStatus;
import jabaclass.product.domain.model.status.ReservationStatus;
import jabaclass.product.domain.model.status.ReservedStatus;
import jabaclass.product.infrastructure.idempotency.ProcessedEventRepository;
import jabaclass.product.infrastructure.kafka.order.OrderEventHandler;
import jabaclass.product.infrastructure.kafka.order.OrderEventsConsumer;
import jabaclass.product.infrastructure.kafka.order.StockReservationEvent;
import jabaclass.product.infrastructure.kafka.order.StockReservationEventHandler;
import jabaclass.product.infrastructure.persistence.ProductDiscountPolicyJpaRepository;
import jabaclass.product.infrastructure.persistence.ProductDiscountPolicyRepositoryAdapter;
import jabaclass.product.infrastructure.persistence.ProductUserJpaRepository;
import jabaclass.product.infrastructure.persistence.ProductUserRepositoryAdapter;
import jabaclass.product.infrastructure.persistence.ScheduleJpaRepository;
import jabaclass.product.infrastructure.persistence.ScheduleRepositoryAdapter;
import jabaclass.product.presentation.controller.ProductPriceController;
import jabaclass.product.presentation.dto.request.StockReservationRequestDto;

@SpringBootTest(
	classes = StockReservationPersistenceTest.App.class,
	webEnvironment = SpringBootTest.WebEnvironment.NONE,
	properties = {
		"spring.datasource.url=jdbc:h2:mem:stock-workflow;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
		"spring.datasource.driver-class-name=org.h2.Driver",
		"spring.jpa.hibernate.ddl-auto=create-drop",
		"spring.sql.init.mode=never"
	})
class StockReservationPersistenceTest {
	@Configuration
	@EnableAutoConfiguration
	@EnableJpaAuditing
	@EntityScan({"jabaclass.product.domain.model", "jabaclass.product.infrastructure.idempotency"})
	@EnableJpaRepositories({"jabaclass.product.infrastructure.persistence",
		"jabaclass.product.infrastructure.idempotency"})
	@Import({
		ScheduleRepositoryAdapter.class,
		ProductDiscountPolicyRepositoryAdapter.class,
		ProductUserRepositoryAdapter.class,
		StockReservationService.class,
		ProductPricingService.class,
		StockReservationEventHandler.class
	})
	static class App {
	}

	@Autowired
	ScheduleJpaRepository schedules;
	@Autowired
	ProductUserJpaRepository attendees;
	@Autowired
	ProductDiscountPolicyJpaRepository discounts;
	@Autowired
	StockReservationService service;
	@Autowired
	ProductPricingService pricing;
	@Autowired
	StockReservationEventHandler eventHandler;
	@Autowired
	ProcessedEventRepository processed;
	@MockitoBean
	ProductUseCase products;
	UUID product, user, schedule;
	Product value;

	@BeforeEach
	void setup() {
		processed.deleteAllInBatch();
		attendees.deleteAllInBatch();
		discounts.deleteAllInBatch();
		schedules.deleteAllInBatch();
		product = UUID.randomUUID();
		user = UUID.randomUUID();
		value =
			Product.builder()
				.id(product)
				.sellerId(UUID.randomUUID())
				.title("수업")
				.maxCapacity(10)
				.price(new BigDecimal("10000"))
				.status(ProductStatus.ENABLE)
				.build();
		when(products.findByIdOrThrow(product)).thenReturn(value);
		schedule =
			schedules
				.saveAndFlush(
					Schedule.builder()
						.productId(product)
						.scheduleDt(LocalDate.now().plusDays(10))
						.startTime(LocalTime.of(10, 0))
						.endTime(LocalTime.of(12, 0))
						.capacity(10)
						.status(ReservedStatus.AVAILABLE)
						.build())
				.getId();
	}

	StockReservationRequestDto request(UUID order) {
		return new StockReservationRequestDto(
			order,
			user,
			schedule,
			2,
			Instant.now().plusSeconds(600),
			product
		);
	}

	@Test
	void checkoutReadsQuantityAndPriceWithoutReservingStock() throws Exception {
		MockMvcBuilders.standaloneSetup(new ProductPriceController(pricing))
			.build()
			.perform(get("/api/v1/products/schedules/{scheduleId}/checkout", schedule).param("quantity", "2"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.productId").value(product.toString()))
			.andExpect(jsonPath("$.quantity").value(2))
			.andExpect(jsonPath("$.remainingCount").value(10))
			.andExpect(jsonPath("$.price.customerPayableAmount").value(20000));

		assertThat(schedules.findById(schedule).orElseThrow().getCapacity()).isEqualTo(10);
		assertThat(attendees.count()).isZero();
	}

	@Test
	void mismatchedProductDoesNotReserveAnotherSchedulesStock() {
		StockReservationRequestDto request = new StockReservationRequestDto(
			UUID.randomUUID(), user, schedule, 2,
			Instant.now().plusSeconds(600), UUID.randomUUID()
		);

		assertThatThrownBy(() -> service.reserve(request))
			.isInstanceOfSatisfying(BusinessException.class,
				error -> assertThat(error.getErrorCode()).isEqualTo(ProductErrorCode.STOCK_SCHEDULE_UNAVAILABLE));
		assertThat(schedules.findById(schedule).orElseThrow().getCapacity()).isEqualTo(10);
	}

	@Test
	void concurrentDuplicateReservationAndRefundChangeCapacityOnce() throws Exception {
		StockReservationRequestDto q = request(UUID.randomUUID());
		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch start = new CountDownLatch(1);
		try {
			Callable<UUID> task =
				() -> {
					start.await();
					return service.reserve(q).reservationId();
				};
			Future<UUID> a = executor.submit(task);
			Future<UUID> b = executor.submit(task);
			start.countDown();
			assertThat(a.get(10, TimeUnit.SECONDS)).isEqualTo(b.get(10, TimeUnit.SECONDS));
		} finally {
			executor.shutdownNow();
		}
		assertThat(schedules.findById(schedule).orElseThrow().getCapacity()).isEqualTo(8);
		assertThat(attendees.count()).isEqualTo(1);
		service.confirm(q);
		service.confirm(q);
		assertThat(attendees.count()).isEqualTo(1);
		service.refund(q);
		service.refund(q);
		assertThat(schedules.findById(schedule).orElseThrow().getCapacity()).isEqualTo(10);
	}

	@Test
	void releaseFirstBlocksLateReservationWithoutIncreasingStock() {
		StockReservationRequestDto q = request(UUID.randomUUID());
		service.release(q);
		assertThatThrownBy(() -> service.reserve(q))
			.isInstanceOfSatisfying(BusinessException.class,
				error -> assertThat(error.getErrorCode()).isEqualTo(
					ProductErrorCode.STOCK_RESERVATION_CLOSED));
		assertThat(schedules.findById(schedule).orElseThrow().getCapacity()).isEqualTo(10);
	}

	@Test
	void releaseOfMissingScheduleStillStoresTombstone() throws Exception {
		StockReservationRequestDto q = new StockReservationRequestDto(
			UUID.randomUUID(),
			user,
			UUID.randomUUID(),
			2,
			Instant.now().plusSeconds(600),
			product
		);
		consume(
			"ORDER_STOCK_RELEASE_REQUESTED",
			q,
			UUID.randomUUID(),
			null
		);
		assertThat(attendees.findByOrderId(q.orderId()).orElseThrow().getStatus())
			.isEqualTo(ReservationStatus.RELEASED);
		assertThat(schedules.findById(schedule).orElseThrow().getCapacity()).isEqualTo(10);
	}

	@Test
	void discountFundingIsCalculatedByQuoteWithoutReserving() {
		discounts.saveAndFlush(
			ProductDiscountPolicy.create(
				product,
				ProductDiscountPolicy.DiscountType.RATE,
				ProductDiscountPolicy.Funding.SELLER,
				new BigDecimal("0.1"),
				Instant.now().minusSeconds(60),
				Instant.now().plusSeconds(600)
			));
		discounts.saveAndFlush(
			ProductDiscountPolicy.create(
				product,
				ProductDiscountPolicy.DiscountType.FIXED,
				ProductDiscountPolicy.Funding.PLATFORM,
				new BigDecimal("1000"),
				Instant.now().minusSeconds(60),
				Instant.now().plusSeconds(600)
			));
		assertThat(pricing.checkout(schedule, 2).price().sellerGrossAmount()).isEqualByComparingTo("18000");
		assertThat(pricing.checkout(schedule, 2).price().customerPayableAmount()).isEqualByComparingTo("16000");
		assertThat(attendees.count()).isZero();
	}

	@Test
	void orderEventsConfirmAndRefundStockWithoutCallingOrder() throws Exception {
		StockReservationRequestDto q = request(UUID.randomUUID());
		service.reserve(q);
		UUID confirm = UUID.randomUUID();
		consume(
			"ORDER_STOCK_CONFIRM_REQUESTED",
			q,
			confirm,
			null
		);
		consume(
			"ORDER_STOCK_CONFIRM_REQUESTED",
			q,
			confirm,
			null
		);
		consume(
			"ORDER_STOCK_CONFIRM_REQUESTED",
			q,
			UUID.randomUUID(),
			null
		);
		assertThat(attendees.findByOrderId(q.orderId()).orElseThrow().getStatus()).isEqualTo(
			ReservationStatus.CONFIRMED);
		assertThat(schedules.findById(schedule).orElseThrow().getCapacity()).isEqualTo(8);
		assertThat(attendees.count()).isEqualTo(1);
		UUID cancellation = UUID.randomUUID();
		consume(
			"ORDER_STOCK_REFUND_REQUESTED",
			q,
			UUID.randomUUID(),
			cancellation
		);
		consume(
			"ORDER_STOCK_REFUND_REQUESTED",
			q,
			UUID.randomUUID(),
			cancellation
		);
		assertThat(attendees.findByOrderId(q.orderId()).orElseThrow().getStatus()).isEqualTo(
			ReservationStatus.REFUNDED);
		assertThat(schedules.findById(schedule).orElseThrow().getCapacity()).isEqualTo(10);
		assertThat(attendees.findAll()).allSatisfy(
			a -> assertThat(a.getStatus()).isEqualTo(ReservationStatus.REFUNDED));
		assertThat(processed.existsById(confirm)).isTrue();
	}

	@Test
	void refundBeforeConfirmationRestoresReservedStockAndLateConfirmationDoesNotResurrectIt() throws Exception {
		StockReservationRequestDto q = request(UUID.randomUUID());
		service.reserve(q);
		consume(
			"ORDER_STOCK_REFUND_REQUESTED",
			q,
			UUID.randomUUID(),
			UUID.randomUUID()
		);
		consume(
			"ORDER_STOCK_CONFIRM_REQUESTED",
			q,
			UUID.randomUUID(),
			null
		);
		assertThat(attendees.findByOrderId(q.orderId()).orElseThrow().getStatus()).isEqualTo(
			ReservationStatus.REFUNDED);
		assertThat(schedules.findById(schedule).orElseThrow().getCapacity()).isEqualTo(10);
		assertThat(attendees.count()).isEqualTo(1);
	}

	@Test
	void releaseEventBeforeReservationBlocksLateReserve() throws Exception {
		StockReservationRequestDto q = request(UUID.randomUUID());
		consume(
			"ORDER_STOCK_RELEASE_REQUESTED",
			q,
			UUID.randomUUID(),
			null
		);
		assertThatThrownBy(() -> service.reserve(q)).isInstanceOfSatisfying(BusinessException.class,
				error -> assertThat(error.getErrorCode()).isEqualTo(
					ProductErrorCode.STOCK_RESERVATION_CLOSED));
		assertThat(schedules.findById(schedule).orElseThrow().getCapacity()).isEqualTo(10);
	}

	private void consume(
		String type,
		StockReservationRequestDto q,
		UUID eventId,
		UUID cancellation
	) throws Exception {
		ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
		StockReservationEvent event = new StockReservationEvent(
			eventId,
			q.orderId(),
			q.userId(),
			q.scheduleId(),
			q.quantity(),
			q.paymentDeadline(),
			cancellation
		);
		ConsumerRecord<String, String> record = new ConsumerRecord<String, String>(
			"order.events",
			0,
			0,
			q.orderId().toString(),
			mapper.writeValueAsString(event)
		);
		record.headers().add("eventType", type.getBytes(java.nio.charset.StandardCharsets.UTF_8));
		new OrderEventsConsumer(mock(OrderEventHandler.class), mapper, eventHandler).consume(record);
	}
}
