package jabaclass.payout.contract;

public record PayoutEnvelope<T>(String version, String entityType, T entityBody) {

	public static <T> PayoutEnvelope<T> of(String type, T body) {
		return new PayoutEnvelope<>("2022-11-16", type, body);
	}
}
