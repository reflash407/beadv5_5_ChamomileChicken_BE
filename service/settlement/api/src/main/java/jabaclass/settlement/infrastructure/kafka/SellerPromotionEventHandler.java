package jabaclass.settlement.infrastructure.kafka;

import org.springframework.stereotype.Component;

import jabaclass.settlement.application.service.grade.SellerProfileService;
import jabaclass.settlement.infrastructure.kafka.dto.SellerApprovedEvent;
import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class SellerPromotionEventHandler {

	private final SellerProfileService sellerProfileService;

	public void handleSellerApproved(SellerApprovedEvent event) {
		sellerProfileService.registerApprovedSeller(event.sellerId(), event.approvedAt());
	}
}
