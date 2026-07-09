package jabaclass.settlement.domain.model.grade;

import java.time.LocalDateTime;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import lombok.Getter;

/** 판매자 승인 사실의 로컬 복제. 회원 가입일로 신규 우대 기간을 추정하지 않는다. */
@Entity
@Table(name = "settlement_seller_profiles")
@Getter
public class SellerProfile {

	@Id
	private UUID sellerId;

	@Column(nullable = false)
	private LocalDateTime registeredAt;

	protected SellerProfile() {
	}

	public SellerProfile(UUID sellerId, LocalDateTime registeredAt) {
		if (sellerId == null || registeredAt == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SELLER_PROFILE, "판매자 승인 정보 필수");
		}
		this.sellerId = sellerId;
		this.registeredAt = registeredAt;
	}
}
