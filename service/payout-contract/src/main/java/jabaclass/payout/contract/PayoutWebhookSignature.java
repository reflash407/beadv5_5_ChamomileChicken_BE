package jabaclass.payout.contract;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class PayoutWebhookSignature {

	public static final String SIGNATURE = "tosspayments-webhook-signature";
	public static final String TRANSMISSION_TIME = "tosspayments-webhook-transmission-time";

	private PayoutWebhookSignature() {
	}

	public static String sign(byte[] payload, String time, String secret) {
		return "v1:" + Base64.getEncoder().encodeToString(digest(payload, time, secret));
	}

	public static boolean verify(byte[] payload, String time, String signatures, String secret) {
		if (time == null || time.isBlank() || signatures == null || secret.isBlank()) {
			return false;
		}
		byte[] expected = digest(payload, time, secret);
		for (String candidate : signatures.split(",")) {
			String signature = candidate.trim();
			if (!signature.startsWith("v1:")) {
				continue;
			}
			try {
				if (MessageDigest.isEqual(expected, Base64.getDecoder().decode(signature.substring(3)))) {
					return true;
				}
			} catch (IllegalArgumentException ignored) {
				// Another signature may still match a rotated key.
			}
		}
		return false;
	}

	private static byte[] digest(byte[] payload, String time, String secret) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			mac.update(payload);
			mac.update((byte) ':');
			return mac.doFinal(time.getBytes(StandardCharsets.UTF_8));
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException("Cannot compute payout webhook signature", e);
		}
	}
}
