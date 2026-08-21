package jabaclass.order.infrastructure.scheduler;

import java.time.Instant;
import java.util.List;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import jabaclass.order.application.service.OrderWorkflowService;
import jabaclass.order.application.service.OrderWorkflowStateService;
import jabaclass.order.domain.model.Order;
import jabaclass.order.domain.model.OrderRefund;
import jabaclass.order.domain.repository.OrderRefundRepository;
import jabaclass.order.domain.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Component
@RequiredArgsConstructor
@Slf4j
public class OrderRecoveryScheduler {

	private final OrderRepository orderRepository;
	private final OrderRefundRepository orderRefundRepository;
	private final OrderWorkflowService orderWorkflowService;
	private final OrderWorkflowStateService orderWorkflowStateService;

	@Scheduled(fixedDelayString = "${order.recovery-delay-ms:15000}")
	public void recover() {
		for (Order order : orderRepository.findRecoverable(Instant.now())) {
			try {
				orderWorkflowService.advance(order.getId());
			} catch (Exception e) {
				orderWorkflowStateService.retry(order.getId(), e);
				log.warn("주문 복구 대기 orderId={}", order.getId(), e);
			}
		}
		for (OrderRefund cancellation :
			orderRefundRepository.findByStatusIn(
				List.of(OrderRefund.Status.PROCESSING))) {
			try {
				orderWorkflowService.cancel(cancellation.getOrderId());
			} catch (Exception e) {
				log.warn("취소 복구 대기 cancellationId={}", cancellation.getId(), e);
			}
		}
	}
}
