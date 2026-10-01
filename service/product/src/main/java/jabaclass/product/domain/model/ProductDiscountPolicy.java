package jabaclass.product.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import jabaclass.product.application.exception.ProductErrorCode;
import jabaclass.product.common.exception.BusinessException;
import lombok.Getter;

/** 상품의 할인 원천. 원래 Product.price를 덮어쓰지 않는다. */
@Entity
@Table(name = "product_discount_policies")
@Getter
public class ProductDiscountPolicy {

	public enum DiscountType {
		FIXED,
		RATE
	}

	/** SELLER는 판매자 매출 차감, PLATFORM은 플랫폼 보전이다. */
	public enum Funding {
		SELLER,
		PLATFORM
	}

	@Id
	private UUID id;

	@Column(nullable = false)
	private UUID productId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private DiscountType discountType;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	private Funding funding;

	@Column(nullable = false, precision = 19, scale = 6)
	private BigDecimal discountValue;

	@Column(nullable = false)
	private Instant startsAt;

	@Column(nullable = false)
	private Instant endsAt;

	@Column(nullable = false)
	private boolean active;

	@org.hibernate.annotations.CreationTimestamp
	private java.time.Instant createdAt;
	@org.hibernate.annotations.UpdateTimestamp
	private java.time.Instant updatedAt;
	@Version
	private Long version;

	protected ProductDiscountPolicy() {
	}

	public static ProductDiscountPolicy create(
		UUID productId,
		DiscountType type,
		Funding funding,
		BigDecimal value,
		Instant start,
		Instant end
	) {
		if (productId == null
			|| type == null
			|| funding == null
			|| value == null
			|| value.signum() <= 0
			|| start == null
			|| end == null
			|| !end.isAfter(start)
			|| (type == DiscountType.RATE && value.compareTo(BigDecimal.ONE) > 0)) {
			throw new BusinessException(ProductErrorCode.DISCOUNT_POLICY_INVALID);
		}
		ProductDiscountPolicy p = new ProductDiscountPolicy();
		p.id = UUID.randomUUID();
		p.productId = productId;
		p.discountType = type;
		p.funding = funding;
		p.discountValue = value;
		p.startsAt = start;
		p.endsAt = end;
		p.active = true;
		return p;
	}

	public boolean appliesAt(Instant at) {
		return active && !at.isBefore(startsAt) && at.isBefore(endsAt);
	}

	public BigDecimal discount(BigDecimal original, int quantity) {
		return (discountType == DiscountType.RATE
			? original.multiply(discountValue)
			: discountValue.multiply(BigDecimal.valueOf(quantity)))
			.setScale(2, RoundingMode.DOWN);
	}

	public void disable() {
		active = false;
	}
}
