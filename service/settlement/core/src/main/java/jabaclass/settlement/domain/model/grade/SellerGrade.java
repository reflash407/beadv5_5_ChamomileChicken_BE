package jabaclass.settlement.domain.model.grade;

import java.math.BigDecimal;
import java.util.UUID;

import jabaclass.settlement.common.error.BusinessException;
import jabaclass.settlement.common.error.SettlementErrorCode;
import jabaclass.settlement.domain.model.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(
	name = "seller_grades",
	indexes = {
		@Index(
			name = "idx_seller_grades_month_seller",
			columnList = "calculated_month, seller_id")
	},
	uniqueConstraints = {
		@UniqueConstraint(
			name = "uk_seller_grades_seller_month",
			columnNames = {"seller_id", "calculated_month"})
	})
public class SellerGrade extends BaseEntity {

	@Column(name = "seller_id", nullable = false)
	private UUID sellerId;

	@Column(name = "seller_grade_policy_id", nullable = false)
	private UUID sellerGradePolicyId;

	@Column(name = "calculated_month", nullable = false, length = 7)
	private String calculatedMonth;

	@Column(precision = 19, scale = 2)
	private BigDecimal gradeBaseAmount;

	public void snapshotBase(BigDecimal amount) {
		gradeBaseAmount = amount;
	}

	public SellerGrade(UUID sellerId, UUID sellerGradePolicyId, String calculatedMonth) {
		validateSellerId(sellerId);
		validateSellerGradePolicyId(sellerGradePolicyId);
		validateCalculatedMonth(calculatedMonth);

		this.sellerId = sellerId;
		this.sellerGradePolicyId = sellerGradePolicyId;
		this.calculatedMonth = calculatedMonth;
	}

	public static SellerGrade create(
		UUID sellerId, UUID sellerGradePolicyId, String calculatedMonth) {
		return new SellerGrade(sellerId, sellerGradePolicyId, calculatedMonth);
	}

	public static SellerGrade forBatch(
		UUID sellerId,
		UUID policyId,
		String month,
		BigDecimal gradeBaseAmount
	) {
		SellerGrade grade = create(sellerId, policyId, month);
		grade.assignId(UUID.randomUUID());
		grade.snapshotBase(gradeBaseAmount);
		return grade;
	}

	public void update(UUID sellerGradePolicyId, String calculatedMonth) {
		validateSellerGradePolicyId(sellerGradePolicyId);
		validateCalculatedMonth(calculatedMonth);

		this.sellerGradePolicyId = sellerGradePolicyId;
		this.calculatedMonth = calculatedMonth;
	}

	private void validateSellerId(UUID sellerId) {
		if (sellerId == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SELLER_GRADE, "판매자 ID는 null일 수 없습니다.");
		}
	}

	private void validateSellerGradePolicyId(UUID sellerGradePolicyId) {
		if (sellerGradePolicyId == null) {
			throw new BusinessException(SettlementErrorCode.INVALID_SELLER_GRADE, "판매자 등급 정책 ID는 null일 수 없습니다.");
		}
	}

	private void validateCalculatedMonth(String calculatedMonth) {
		if (calculatedMonth == null || calculatedMonth.isBlank()) {
			throw new BusinessException(SettlementErrorCode.INVALID_SELLER_GRADE, "등급 산정 월은 비어 있을 수 없습니다.");
		}
	}
}
