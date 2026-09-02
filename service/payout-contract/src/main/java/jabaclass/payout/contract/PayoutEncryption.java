package jabaclass.payout.contract;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.UUID;

import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.JWEObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jose.crypto.DirectEncrypter;

public final class PayoutEncryption {

	public static final String SECURITY_HEADER = "TossPayments-api-security-mode";
	private static final DateTimeFormatter ISSUED_AT = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssxxx");
	private final byte[] key;

	public PayoutEncryption(String hexKey) {
		key = HexFormat.of().parseHex(hexKey);
		if (key.length != 32) {
			throw new IllegalArgumentException("A256GCM requires a 32-byte key");
		}
	}

	public String encrypt(String json) throws JOSEException {
		JWEHeader header = new JWEHeader.Builder(JWEAlgorithm.DIR, EncryptionMethod.A256GCM)
			.customParam("iat", OffsetDateTime.now().format(ISSUED_AT))
			.customParam("nonce", UUID.randomUUID().toString())
			.build();
		JWEObject object = new JWEObject(header, new Payload(json));
		object.encrypt(new DirectEncrypter(key));
		return object.serialize();
	}

	public String decrypt(String compact) throws java.text.ParseException, JOSEException {
		JWEObject object = JWEObject.parse(compact);
		if (!JWEAlgorithm.DIR.equals(object.getHeader().getAlgorithm())
			|| !EncryptionMethod.A256GCM.equals(object.getHeader().getEncryptionMethod())) {
			throw new JOSEException("Unsupported payout encryption");
		}
		object.decrypt(new DirectDecrypter(key));
		return object.getPayload().toString();
	}
}
