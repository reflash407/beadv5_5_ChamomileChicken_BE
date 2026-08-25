package jabaclass.order.application.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Service;

import jabaclass.order.application.dto.InternalRefundResponseDto;
import jabaclass.order.application.dto.PaymentPrepareResponseDto;
import jabaclass.order.application.exception.OrderResourceRejectedException;
import jabaclass.order.application.port.external.DepositHoldPort;
import jabaclass.order.application.port.external.PaymentPort;
import jabaclass.order.application.port.external.ProductPricePort;
import jabaclass.order.application.port.external.StockReservationPort;
import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderRefund;
import jabaclass.order.domain.model.OrderPriceSnapshot;
import lombok.RequiredArgsConstructor;

/** DB 트랜잭션 밖의 원격 호출과 재개. 결과를 저장하기 전 중단돼도 같은 업무 키로 반복한다. */
@Service
@RequiredArgsConstructor
public class OrderWorkflowService {

	private final OrderWorkflowStateService orderWorkflowStateService;
	private final ProductPricePort productPricePort;
	private final StockReservationPort stockReservationPort;
	private final DepositHoldPort depositHoldPort;
	private final PaymentPort paymentPort;
	private final OrderRefundService orderRefundService;

	public Order advance(UUID orderId) {
		return advance(orderWorkflowStateService.get(orderId));
	}

	public Order advance(Order order) {
		UUID orderId = order.getId();
		if (!order.isPending()) {
			return order;
		}

		boolean pricePending = order.getPgAmount() == null;
		try {
			if (pricePending && Instant.now().isBefore(order.getPaymentDeadline())) {
				OrderPriceSnapshot price = productPricePort.quote(order.getProductScheduleId(), order.getQuantity());
				order = orderWorkflowStateService.quote(orderId, price);
				pricePending = false;
			}

			if (!order.isPending()) {
				return order;
			}

			return orderWorkflowStateService.observePayment(orderId, nextPayment(order));
		} catch (OrderResourceRejectedException rejection) {
			return orderWorkflowStateService.rejectPreparation(orderId, rejection, pricePending);
		}
	}

	private PaymentPrepareResponseDto nextPayment(Order order) {
		if (!Instant.now().isBefore(order.getPaymentDeadline())) {
			BigDecimal pgAmount = order.getPgAmount() == null ? BigDecimal.ZERO : order.getPgAmount();
			return paymentPort.expire(order.getId(), pgAmount, order.getPaymentDeadline());
		}

		if (order.getPaymentId() != null) {
			return paymentPort.get(order.getId());
		}

		// 두 서비스가 orderId로 기존 처리를 확인한다. 확보 결과를 Order에 복제하지 않는다.
		stockReservationPort.reserve(order);
		if (order.getDepositAmount().signum() > 0) {
			depositHoldPort.hold(order);
		}

		String paymentMethod = order.getPgAmount().signum() == 0 ? null : order.getPaymentMethod();

		return paymentPort.prepare(
			order.getId(),
			order.getPgAmount(),
			paymentMethod,
			order.getPaymentDeadline()
		);
	}

	public void cancel(UUID orderId) {
		Order order = orderWorkflowStateService.get(orderId);
		OrderRefund cancellation = orderRefundService.cancellation(orderId);
		if (cancellation.getStatus() == OrderRefund.Status.PROCESSING) {
			InternalRefundResponseDto response = paymentPort.cancel(
				orderId,
				order.getPaymentId(),
				cancellation.getPgRefundAmount(),
				cancellation.getId()
			);
			orderRefundService.refundRequested(orderId, response);
		}
	}
}
