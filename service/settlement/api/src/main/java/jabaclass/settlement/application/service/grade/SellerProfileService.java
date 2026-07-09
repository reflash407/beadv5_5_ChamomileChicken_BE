package jabaclass.settlement.application.service.grade;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.application.service.promotion.NewSellerPromotionService;
import jabaclass.settlement.domain.model.grade.SellerProfile;
import jabaclass.settlement.domain.repository.SellerProfileRepository;
import lombok.RequiredArgsConstructor;

/** 승인 사실과 신규 우대 할당을 같은 트랜잭션으로 등록한다. */
@Service
@RequiredArgsConstructor
public class SellerProfileService {

	private final SellerProfileRepository sellerProfileRepository;
	private final NewSellerPromotionService newSellerPromotionService;

	@Transactional
	public void registerApprovedSeller(UUID sellerId, LocalDateTime approvedAt) {
		Optional<SellerProfile> existing = sellerProfileRepository.findById(sellerId);
		if (existing.isPresent() && !existing.get().getRegisteredAt().equals(approvedAt)) {
			throw new BusinessException(SettlementErrorCode.SELLER_APPROVAL_CONFLICT);
		}

		if (existing.isEmpty()) {
			sellerProfileRepository.saveAndFlush(new SellerProfile(sellerId, approvedAt));
		}
		newSellerPromotionService.register(sellerId, approvedAt);
	}
}
