package jabaclass.product.application.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jabaclass.product.common.exception.BusinessException;
import jabaclass.product.application.exception.ProductErrorCode;
import jabaclass.product.application.usecase.ProductPricingUseCase;
import jabaclass.product.application.usecase.ProductUseCase;
import jabaclass.product.domain.model.Product;
import jabaclass.product.domain.model.ProductDiscountPolicy;
import jabaclass.product.domain.model.ProductPriceQuote;
import jabaclass.product.domain.model.Schedule;
import jabaclass.product.domain.model.status.ProductStatus;
import jabaclass.product.domain.model.status.ReservedStatus;
import jabaclass.product.domain.repository.ProductDiscountPolicyRepository;
import jabaclass.product.domain.repository.ScheduleRepository;
import jabaclass.product.presentation.dto.response.ProductPriceQuoteResponseDto;
import jabaclass.product.presentation.dto.response.ScheduleCheckoutResponseDto;
import lombok.RequiredArgsConstructor;

/** 상품 상세 견적과 예약 시 가격 계산이 동일한 정책을 사용한다. */
@Service
@RequiredArgsConstructor
public class ProductPricingService implements ProductPricingUseCase {

	private final ProductDiscountPolicyRepository productDiscountPolicyRepository;
	private final ProductUseCase productUseCase;
	private final ScheduleRepository scheduleRepository;

	@Transactional(readOnly = true)
	@Override
	public ProductPriceQuoteResponseDto get(
		UUID productId, int quantity) {
		return ProductPriceQuoteResponseDto.from(
			calculate(productUseCase.findByIdOrThrow(productId), quantity, Instant.now()));
	}

	@Transactional(readOnly = true)
	@Override
	public ScheduleCheckoutResponseDto checkout(UUID scheduleId, int quantity) {
		Schedule schedule = scheduleRepository.findByIdAndDeleteDtIsNull(scheduleId)
			.orElseThrow(() -> new BusinessException(ProductErrorCode.STOCK_SCHEDULE_UNAVAILABLE));
		Product product = productUseCase.findByIdOrThrow(schedule.getProductId());
		LocalDateTime classStartAt = schedule.getScheduleDt().atTime(schedule.getStartTime());
		Instant now = Instant.now();
		if (schedule.getStatus() == ReservedStatus.CLOSED
			|| product.getDeleteDt() != null || product.getStatus() != ProductStatus.ENABLE
			|| !classStartAt.isAfter(LocalDateTime.ofInstant(now, ZoneId.of("Asia/Seoul")))) {
			throw new BusinessException(ProductErrorCode.STOCK_SCHEDULE_UNAVAILABLE);
		}

		return new ScheduleCheckoutResponseDto(
			product.getId(),
			product.getSellerId(),
			product.getTitle(),
			schedule.getId(),
			classStartAt,
			quantity,
			schedule.getCapacity(),
			ProductPriceQuoteResponseDto.from(calculate(product, quantity, now))
		);
	}

	@Transactional(readOnly = true)
	public ProductPriceQuote calculate(Product product, int quantity, Instant at) {
		if (quantity <= 0) {
			throw new BusinessException(ProductErrorCode.QUANTITY_INVALID);
		}

		BigDecimal originalAmount = product.getPrice().multiply(BigDecimal.valueOf(quantity));
		BigDecimal sellerDiscountAmount = BigDecimal.ZERO, platformDiscountAmount = BigDecimal.ZERO;
		UUID sellerDiscountPolicyId = null, platformDiscountPolicyId = null;
		for (ProductDiscountPolicy policy : productDiscountPolicyRepository.findByProductIdAndActiveTrue(
			product.getId())) {
			if (!policy.appliesAt(at)) {
				continue;
			}

			if (policy.getFunding() == ProductDiscountPolicy.Funding.SELLER) {
				if (sellerDiscountPolicyId != null) {
					throw new BusinessException(ProductErrorCode.SELLER_DISCOUNT_DUPLICATE);
				}

				sellerDiscountAmount = policy.discount(originalAmount, quantity);
				sellerDiscountPolicyId = policy.getId();
			} else {
				if (platformDiscountPolicyId != null) {
					throw new BusinessException(ProductErrorCode.PLATFORM_DISCOUNT_DUPLICATE);
				}

				platformDiscountAmount = policy.discount(originalAmount, quantity);
				platformDiscountPolicyId = policy.getId();
			}
		}
		if (originalAmount.subtract(sellerDiscountAmount).subtract(platformDiscountAmount).signum() < 0) {
			throw new BusinessException(ProductErrorCode.DISCOUNT_EXCEEDS_PRICE);
		}

		return new ProductPriceQuote(
			product.getPrice(),
			originalAmount,
			sellerDiscountAmount,
			platformDiscountAmount,
			originalAmount.subtract(sellerDiscountAmount),
			originalAmount.subtract(sellerDiscountAmount).subtract(platformDiscountAmount),
			sellerDiscountPolicyId,
			platformDiscountPolicyId
		);
	}
}
