package jabaclass.settlement.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.util.ReflectionTestUtils;

import jabaclass.settlement.application.dto.calculation.OriginalPaymentCalculation;
import jabaclass.settlement.application.dto.calculation.SettlementCalculationInput;
import jabaclass.settlement.application.dto.calculation.SettlementTargetUpdate;
import jabaclass.settlement.application.service.calculation.SettlementCalculateService;
import jabaclass.settlement.application.service.calculation.SettlementCalculationChunk;
import jabaclass.settlement.application.service.calculation.SettlementFeeCalculator;
import jabaclass.settlement.application.service.calculation.SettlementPaymentCalculationService;
import jabaclass.settlement.application.service.calculation.SettlementPaymentPolicyService;
import jabaclass.settlement.application.service.calculation.SettlementRefundCalculationService;
import jabaclass.settlement.application.service.promotion.SellerPromotionPolicyService;
import jabaclass.settlement.domain.model.grade.SellerGrade;
import jabaclass.settlement.domain.model.grade.SellerGradePolicy;
import jabaclass.settlement.domain.model.grade.SellerGradeType;
import jabaclass.settlement.domain.model.grade.SellerProfile;
import jabaclass.settlement.domain.model.promotion.PromotionType;
import jabaclass.settlement.domain.model.promotion.SellerPromotion;
import jabaclass.settlement.domain.model.promotion.SettlementPromotion;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculation;
import jabaclass.settlement.domain.model.settlement.SettlementTargetCalculationStatus;
import jabaclass.settlement.domain.model.settlement.SettlementTargetType;
import jabaclass.settlement.domain.repository.SettlementCalculationQueryRepository;
import jabaclass.settlement.domain.repository.SettlementCalculationRepository;
import jabaclass.settlement.domain.repository.SettlementMonthlyPreparationRepository;

class SettlementCalculateServiceTest {

	private final UUID seller = UUID.randomUUID();
	private final UUID payment = UUID.randomUUID();
	private final UUID order = UUID.randomUUID();
	private final UUID product = UUID.randomUUID();
	private final LocalDateTime at = LocalDateTime.of(
		2026,
		3,
		10,
		0,
		0
	);

	private SettlementCalculationQueryRepository queries;
	private SettlementCalculationRepository writes;
	private SettlementCalculateService service;

	@BeforeEach
	void setup() {
		queries = mock(SettlementCalculationQueryRepository.class);
		writes = mock(SettlementCalculationRepository.class);
		SettlementMonthlyPreparationRepository preparation = mock(SettlementMonthlyPreparationRepository.class);
		when(preparation.findPreparingIdsBySeller("2026-03", Set.of(seller)))
			.thenReturn(Map.of(seller, UUID.randomUUID()));

		SellerPromotionPolicyService promotions = new SellerPromotionPolicyService();

		service = new SettlementCalculateService(
			queries,
			writes,
			new SettlementCalculationChunk(
				queries,
				preparation,
				new SettlementPaymentPolicyService(queries, promotions),
				new SettlementPaymentCalculationService(new SettlementFeeCalculator()),
				new SettlementRefundCalculationService()
			)
		);
	}

	@Test
	void refundKeepsHistoricalPolicyAndActualFee() {
		SettlementTargetCalculation original = original("360");
		useOriginal(original);

		service.calculate("2026-03", List.of(input(SettlementTargetType.REFUND, "-7200")));

		assertThat(written()).singleElement().satisfies(refund -> {
			assertThat(refund.getFeeAmount()).isEqualByComparingTo("-288");
			assertThat(refund.getNetAmount()).isEqualByComparingTo("-6912");
			assertThat(refund.getOriginalPaymentTargetCalculationId()).isEqualTo(original.getId());
			assertThat(refund.getAppliedFeeRate()).isEqualByComparingTo(original.getAppliedFeeRate());
			assertThat(refund.getAppliedPromotionId()).isEqualTo(original.getAppliedPromotionId());
		});
		verify(queries, never()).findSellerProfiles(any());
		verify(queries, never()).findGradePolicies(any());
		verify(queries, never()).findGrades(any(), any());
	}

	@Test
	void fullRefundReversesActualFeeIncludingRoundingRemainder() {
		useOriginal(original("359.99"));

		service.calculate("2026-03", List.of(input(SettlementTargetType.REFUND, "-9000")));

		assertThat(written().getFirst().getFeeAmount()).isEqualByComparingTo("-359.99");
	}

	@Test
	void zeroReversalCreatesZeroCalculationLinkedToOriginal() {
		SettlementTargetCalculation original = original("360");
		useOriginal(original);

		service.calculate("2026-03", List.of(input(SettlementTargetType.REFUND, "0")));

		assertThat(written().getFirst().getFeeAmount()).isEqualByComparingTo("0");
		assertThat(written().getFirst().getOriginalPaymentTargetCalculationId()).isEqualTo(original.getId());
	}

	@Test
	void missingOriginalIsHeldWithoutCurrentPolicyFallback() {
		service.calculate("2026-03", List.of(input(SettlementTargetType.REFUND, "-7200")));

		assertThat(written()).isEmpty();
		assertThat(updates()).singleElement().satisfies(update -> {
			assertThat(update.status()).isEqualTo(SettlementTargetCalculationStatus.ON_HOLD);
			assertThat(update.reason()).contains("원매출");
		});
		verify(queries, never()).findGradePolicies(any());
	}

	@Test
	void refundWithoutCancellationIdIsHeldEvenWithOriginalCalculation() {
		useOriginal(original("360"));

		service.calculate("2026-03", List.of(input(SettlementTargetType.REFUND, "-7200", 2, null)));

		assertThat(written()).isEmpty();
		assertThat(updates()).singleElement().satisfies(update -> {
			assertThat(update.status()).isEqualTo(SettlementTargetCalculationStatus.ON_HOLD);
			assertThat(update.reason()).contains("환불 추적 ID 누락");
		});
	}

	@Test
	void refundDatedBeforeItsOriginalPaymentIsInvalid() {
		useOriginal(original("360"), at.plusSeconds(1));

		service.calculate("2026-03", List.of(input(SettlementTargetType.REFUND, "-7200")));

		assertThat(written()).isEmpty();
		assertThat(updates()).singleElement().satisfies(update -> {
			assertThat(update.status()).isEqualTo(SettlementTargetCalculationStatus.INVALID);
			assertThat(update.reason()).contains("원결제 발생 시각보다 이릅니다");
		});
	}

	@Test
	void excessiveReversalOrWrongQuantityIsHeld() {
		useOriginal(original("360"));
		SettlementCalculationInput wrongQuantity = input(SettlementTargetType.REFUND, "-100", 1);

		service.calculate("2026-03", List.of(input(SettlementTargetType.REFUND, "-9001"), wrongQuantity));

		assertThat(written()).isEmpty();
		assertThat(updates()).allSatisfy(
			update -> assertThat(update.status()).isEqualTo(SettlementTargetCalculationStatus.ON_HOLD)
		);
	}

	@Test
	void thousandSalesFetchEachDependencyOnceAndWriteOneBatch() {
		when(queries.findSellerProfiles(Set.of(seller))).thenReturn(
			Map.of(seller, new SellerProfile(seller, at.minusYears(1)))
		);
		SellerGradePolicy policy = gradePolicy(SellerGradeType.BASIC, "0.04");
		useGrade(policy);
		List<SettlementCalculationInput> items = IntStream.range(0, 1_000)
			.mapToObj(index -> input(SettlementTargetType.PAYMENT, "9000"))
			.toList();

		service.calculate("2026-03", items);

		assertThat(written()).hasSize(1_000).allSatisfy(
			row -> assertThat(row.getFeeAmount()).isEqualByComparingTo("360")
		);
		assertThat(updates()).hasSize(1_000);
		verify(queries).findExistingCalculations(any());
		verify(queries).findSellerProfiles(any());
		verify(queries).findGrades(any(), any());
		verify(queries).findGradePolicies(Set.of(policy.getId()));
		verify(queries).findPromotionAssignments(any(), any(), any());
		verify(queries).findPromotions(any());
	}

	@Test
	void missingMonthlyGradeHoldsPaymentWithoutCreatingCalculation() {
		when(queries.findSellerProfiles(any())).thenReturn(
			Map.of(seller, new SellerProfile(seller, at.minusYears(1)))
		);

		service.calculate("2026-03", List.of(input(SettlementTargetType.PAYMENT, "9000")));

		assertThat(written()).isEmpty();
		assertThat(updates()).singleElement().satisfies(update -> {
			assertThat(update.status()).isEqualTo(SettlementTargetCalculationStatus.ON_HOLD);
			assertThat(update.reason()).isEqualTo("판매자 월별 등급 누락: 2026-03");
		});
	}

	@Test
	void missingHistoricalGradePolicyHoldsPayment() {
		when(queries.findSellerProfiles(any())).thenReturn(
			Map.of(seller, new SellerProfile(seller, at.minusYears(1)))
		);
		when(queries.findGrades(any(), any())).thenReturn(
			List.of(SellerGrade.forBatch(seller, UUID.randomUUID(), "2026-03", BigDecimal.ZERO))
		);

		service.calculate("2026-03", List.of(input(SettlementTargetType.PAYMENT, "9000")));

		assertThat(written()).isEmpty();
		assertThat(updates().getFirst().reason()).isEqualTo("등급 정책 이력 누락");
	}

	@Test
	void newSellerUsesAssignedHistoricalDiscountPolicyInBulk() {
		SettlementPromotion promotion = promotion("0.01");
		ReflectionTestUtils.setField(promotion, "applicationType", SettlementPromotion.ApplicationType.RATE_DISCOUNT);

		when(queries.findSellerProfiles(any())).thenReturn(
			Map.of(seller, new SellerProfile(seller, at.minusDays(29)))
		);
		useGrade(gradePolicy(SellerGradeType.BASIC, "0.05"));
		when(queries.findPromotionAssignments(any(), any(), any())).thenReturn(
			List.of(SellerPromotion.assign(seller, promotion, at.minusDays(29)))
		);
		when(queries.findPromotions(Set.of(promotion.getId()))).thenReturn(Map.of(promotion.getId(), promotion));

		service.calculate("2026-03", List.of(input(SettlementTargetType.PAYMENT, "9000")));

		assertThat(written()).singleElement().satisfies(row -> {
			assertThat(row.getAppliedFeeRate()).isEqualByComparingTo("0.04");
			assertThat(row.getPromotionDiscountRate()).isEqualByComparingTo("0.01");
			assertThat(row.getFeeAmount()).isEqualByComparingTo("360");
			assertThat(row.getAppliedPromotionId()).isEqualTo(promotion.getId());
		});
	}

	@Test
	void databaseErrorsEscapeInsteadOfBeingChangedToBusinessHolds() {
		useOriginal(original("360"));
		doThrow(new DataAccessResourceFailureException("db")).when(writes).insertCalculations(any());

		assertThatThrownBy(() -> service.calculate("2026-03", List.of(input(SettlementTargetType.REFUND, "-7200"))))
			.isInstanceOf(DataAccessResourceFailureException.class);
		verify(writes, never()).updateTargets(any());
	}

	private SettlementCalculationInput input(SettlementTargetType type, String amount) {
		return input(type, amount, 2);
	}

	private SettlementCalculationInput input(SettlementTargetType type, String amount, int quantity) {
		UUID cancellationId = type == SettlementTargetType.REFUND ? UUID.randomUUID() : null;
		return input(type, amount, quantity, cancellationId);
	}

	private SettlementCalculationInput input(
		SettlementTargetType type,
		String amount,
		int quantity,
		UUID cancellationId
	) {
		return new SettlementCalculationInput(
			UUID.randomUUID(),
			seller,
			order,
			payment,
			type == SettlementTargetType.REFUND ? UUID.randomUUID() : null,
			cancellationId,
			product,
			type,
			"2026-03",
			new BigDecimal(amount),
			at,
			quantity
		);
	}

	private SettlementTargetCalculation original(String fee) {
		SellerGradePolicy policy = gradePolicy(SellerGradeType.BASIC, "0.05");
		SellerGrade grade = SellerGrade.forBatch(
			seller,
			policy.getId(),
			"2026-02",
			BigDecimal.ZERO
		);

		return SettlementTargetCalculation.calculatedPayment(
			UUID.randomUUID(),
			"2026-02",
			seller,
			new BigDecimal("9000"),
			grade,
			policy,
			promotion("0.04"),
			new BigDecimal("0.04"),
			new BigDecimal(fee)
		);
	}

	private void useGrade(SellerGradePolicy policy) {
		when(queries.findGrades(any(), any())).thenReturn(
			List.of(SellerGrade.forBatch(seller, policy.getId(), "2026-03", BigDecimal.ZERO))
		);
		when(queries.findGradePolicies(Set.of(policy.getId()))).thenReturn(Map.of(policy.getId(), policy));
	}

	private SellerGradePolicy gradePolicy(SellerGradeType type, String rate) {
		SellerGradePolicy policy = new SellerGradePolicy(
			type,
			1,
			BigDecimal.ZERO,
			null,
			new BigDecimal(rate),
			true,
			at.minusYears(5),
			null
		);
		ReflectionTestUtils.setField(policy, "id", UUID.randomUUID());
		return policy;
	}

	private SettlementPromotion promotion(String rate) {
		SettlementPromotion promotion = new SettlementPromotion(
			"신규 판매자 우대",
			PromotionType.NEW_SELLER,
			new BigDecimal(rate),
			30,
			true
		);
		ReflectionTestUtils.setField(promotion, "id", UUID.randomUUID());
		return promotion;
	}

	private void useOriginal(SettlementTargetCalculation calculation) {
		useOriginal(calculation, at.minusDays(1));
	}

	private void useOriginal(SettlementTargetCalculation calculation, LocalDateTime occurredAt) {
		when(queries.findOriginalPayments(Set.of(payment))).thenReturn(
			Map.of(payment, new OriginalPaymentCalculation(
				calculation,
				order,
				payment,
				product,
				occurredAt,
				2
			))
		);
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private List<SettlementTargetCalculation> written() {
		ArgumentCaptor<List<SettlementTargetCalculation>> capture = ArgumentCaptor.forClass((Class)List.class);
		verify(writes).insertCalculations(capture.capture());
		return capture.getValue();
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private List<SettlementTargetUpdate> updates() {
		ArgumentCaptor<List<SettlementTargetUpdate>> capture = ArgumentCaptor.forClass((Class)List.class);
		verify(writes).updateTargets(capture.capture());
		return capture.getValue();
	}
}
