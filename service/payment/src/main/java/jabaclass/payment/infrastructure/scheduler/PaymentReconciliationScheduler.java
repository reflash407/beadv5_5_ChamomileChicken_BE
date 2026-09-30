package jabaclass.payment.infrastructure.scheduler;

import java.util.List;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import jabaclass.payment.application.service.PaymentService;
import jabaclass.payment.domain.model.Payment;
import jabaclass.payment.domain.model.PaymentStatus;
import jabaclass.payment.domain.model.PaymentCancellation;
import jabaclass.payment.infrastructure.persistence.PaymentJpaRepository;
import jabaclass.payment.infrastructure.persistence.PaymentCancellationJpaRepository;
import jabaclass.payment.presentation.dto.request.InternalRefundRequestDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Component
@RequiredArgsConstructor
@Slf4j
public class PaymentReconciliationScheduler {

	private final PaymentJpaRepository payments;
	private final PaymentCancellationJpaRepository refunds;
	private final PaymentService service;

	@Scheduled(fixedDelayString = "${payment.reconcile-delay-ms:15000}")
	public void reconcile() {
		for (Payment p :
			payments.findByStatusIn(List.of(PaymentStatus.UNKNOWN, PaymentStatus.CONFIRMING))) {
			try {
				service.reconcile(p.getId());
			} catch (Exception e) {
				log.warn("PG 승인 확인 재시도 paymentId={}", p.getId(), e);
			}
		}
		for (PaymentCancellation r :
			refunds.findByStatusIn(
				List.of(
					jabaclass.payment.domain.model.PaymentCancellationStatus.UNKNOWN,
					jabaclass.payment.domain.model.PaymentCancellationStatus.PENDING))) {
			try {
				service.cancel(
					new InternalRefundRequestDto(
						r.getOrderId(),
						r.getPaymentId(),
						r.getPgRefundAmount(),
						r.getOrderRefundId()
					));
			} catch (Exception e) {
				log.warn("PG 취소 확인 재시도 refundId={}", r.getId(), e);
			}
		}
	}
}
