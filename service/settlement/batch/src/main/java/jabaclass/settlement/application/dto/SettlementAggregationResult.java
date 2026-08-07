package jabaclass.settlement.application.dto;

/** 정산 생성 수와 이번 실행에서 합산하지 않은 판매자 수. */
public record SettlementAggregationResult(int finalized, int skipped) {
}
