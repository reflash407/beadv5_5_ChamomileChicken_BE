package jabaclass.order.application.service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.order.common.error.BusinessException;
import jabaclass.order.application.exception.OrderErrorCode;
import jabaclass.order.application.dto.PaymentCompletedEvent;
import jabaclass.order.application.dto.PaymentRefundCompletedEvent;
import jabaclass.order.application.port.internal.OrderUseCase;
import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderRefund;
import jabaclass.order.domain.model.OrderStatus;
import jabaclass.order.domain.repository.OrderRepository;
import jabaclass.order.presentation.dto.request.CreateOrderRequestDto;
import jabaclass.order.presentation.dto.request.OrderBulkReadRequestDto;
import jabaclass.order.presentation.dto.response.CreateOrderResponseDto;
import jabaclass.order.presentation.dto.response.OrderRefundInfoResponseDto;
import jabaclass.order.presentation.dto.response.OrderResponseDto;
import jabaclass.order.presentation.dto.response.OrderSettlementItemResponseDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class OrderService implements OrderUseCase {

	private static final BigDecimal MAX_PG_AMOUNT = BigDecimal.valueOf(Integer.MAX_VALUE);

	private final OrderRepository orderRepository;
	private final OrderWorkflowStateService orderWorkflowStateService;
	private final OrderWorkflowService orderWorkflowService;
	private final OrderRefundService orderRefundService;

	@Override
	public CreateOrderResponseDto create(UUID userId, CreateOrderRequestDto request) {
		if (request == null || request.requestKey() == null || request.requestKey().isBlank()) {
			throw new BusinessException(OrderErrorCode.ORDER_REQUEST_KEY_REQUIRED);
		}
		if (request.couponId() != null) {
			throw new BusinessException(OrderErrorCode.ORDER_COUPON_UNSUPPORTED);
		}
		if (request.expectedPgAmount() == null || request.expectedPgAmount().signum() < 0
			|| request.expectedPgAmount().stripTrailingZeros().scale() > 0
			|| request.expectedPgAmount().compareTo(MAX_PG_AMOUNT) > 0) {
			throw new BusinessException(OrderErrorCode.ORDER_EXPECTED_PG_AMOUNT_INVALID);
		}

		Order order;

		try {
			order = orderWorkflowStateService.begin(userId, request, fingerprint(request));
		} catch (DataIntegrityViolationException e) {
			// 유니크 경합의 롤백 이후 새 트랜잭션에서 기존 주문과 본문을 확인한다.
			order = orderWorkflowStateService.begin(userId, request, fingerprint(request));
		}

		try {
			order = orderWorkflowService.advance(order);
		} catch (Exception e) {
			order = orderWorkflowStateService.retry(order.getId(), e);
			log.warn("주문 재개 대기 orderId={}", order.getId(), e);
		}

		return CreateOrderResponseDto.of(order);
	}

	@Override
	public void refund(UUID userId, UUID orderId) {
		orderRefundService.beginCancellation(orderId, userId);

		try {
			orderWorkflowService.cancel(orderId);
		} catch (Exception e) {
			log.warn("주문 취소 재개 대기 orderId={}", orderId, e);
		}
	}

	@Transactional(readOnly = true)
	@Override
	public OrderResponseDto getById(UUID userId, UUID orderId) {
		return OrderResponseDto.from(owned(userId, orderId));
	}

	@Transactional(readOnly = true)
	@Override
	public List<OrderResponseDto> getOrders(UUID userId, OrderStatus status) {
		return (status == null
			? orderRepository.findAllByUserId(userId)
			: orderRepository.findAllByUserIdAndStatus(userId, status))
			.stream().map(OrderResponseDto::from).toList();
	}

	@Override
	public OrderRefundInfoResponseDto getRefundInfo(UUID userId, UUID orderId) {
		Order order = owned(userId, orderId);
		OrderRefund cancellation = orderRefundService.cancellation(orderId);
		LocalDate classDate = cancellation.getClassStartDate();

		return OrderRefundInfoResponseDto.of(classDate, order, cancellation);
	}

	@Transactional(readOnly = true)
	@Override
	public List<OrderSettlementItemResponseDto> getOrdersByIds(OrderBulkReadRequestDto request) {
		if (request == null || request.orderIds() == null || request.orderIds().isEmpty()) {
			return List.of();
		}

		return orderRepository.findAllByIds(request.orderIds().stream().distinct().toList()).stream()
			.map(OrderSettlementItemResponseDto::from)
			.toList();
	}

	@Override
	public boolean validatePaymentAmount(
		UUID orderId,
		UUID payment,
		UUID userId,
		BigDecimal amount
	) {
		return orderWorkflowStateService.get(orderId).canConfirm(payment, userId, amount);
	}

	@Override
	public void completePayment(PaymentCompletedEvent event) {
		orderWorkflowStateService.success(event);
	}

	@Override
	public void completeRefund(PaymentRefundCompletedEvent event) {
		orderRefundService.refundConfirmed(event);
	}

	@Override
	public void failPayment(UUID event, UUID orderId, UUID payment) {
		orderWorkflowStateService.compensateEvent(event, orderId, payment, false);
	}

	@Override
	public void expireOrder(UUID event, UUID orderId, UUID payment) {
		orderWorkflowStateService.compensateEvent(event, orderId, payment, true);
	}

	private Order owned(UUID userId, UUID orderId) {
		Order order = orderWorkflowStateService.get(orderId);
		if (!order.isOwnedBy(userId)) {
			throw new BusinessException(OrderErrorCode.ORDER_ACCESS_DENIED);
		}

		return order;
	}

	private String fingerprint(CreateOrderRequestDto request) {
		try {
			String value =
				request.productId()
					+ ":"
					+ request.productScheduleId()
					+ ":"
					+ request.quantity()
					+ ":"
					+ request.productPrice().stripTrailingZeros().toPlainString()
					+ ":"
					+ request.depositAmount().stripTrailingZeros().toPlainString()
					+ ":"
					+ (request.paymentMethod() == null ? "TOSS" : request.paymentMethod());

			return HexFormat.of()
				.formatHex(
					MessageDigest.getInstance("SHA-256")
						.digest(value.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
