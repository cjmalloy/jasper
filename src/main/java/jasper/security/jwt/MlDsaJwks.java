package jasper.security.jwt;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.crypto.factories.DefaultJWSVerifierFactory;
import com.nimbusds.jose.jca.JCAContext;
import com.nimbusds.jose.proc.JWSKeySelector;
import com.nimbusds.jose.proc.JWSVerifierFactory;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.Base64URL;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jwt.proc.ConfigurableJWTProcessor;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * ML-DSA (FIPS 204) JWS verification with <code>AKP</code> keys from a JWKS endpoint (RFC 9964).
 * Nimbus skips <code>AKP</code> keys, so they are downloaded and cached here, and verified with the JDK provider.
 */
public class MlDsaJwks {
	static final Duration CACHE_TTL = Duration.ofMinutes(5);
	static final Duration MIN_REFRESH = Duration.ofSeconds(30);

	/** Public key length in bytes and the last byte of the id-ml-dsa-* OID (2.16.840.1.101.3.4.3.17-19). */
	record Params(int length, byte oid) {}
	static final Map<JWSAlgorithm, Params> ALGORITHMS = Map.of(
		new JWSAlgorithm("ML-DSA-44"), new Params(1312, (byte) 0x11),
		new JWSAlgorithm("ML-DSA-65"), new Params(1952, (byte) 0x12),
		new JWSAlgorithm("ML-DSA-87"), new Params(2592, (byte) 0x13));

	record AkpKey(String kid, JWSAlgorithm alg, PublicKey key) {}

	private final String jwksUri;
	private final RestTemplate restTemplate;
	private List<AkpKey> keys;
	private Instant fetched = Instant.EPOCH;
	private Instant attempted = Instant.EPOCH;

	public MlDsaJwks(String jwksUri, RestTemplate restTemplate) {
		this.jwksUri = jwksUri;
		this.restTemplate = restTemplate;
	}

	/**
	 * Accept ML-DSA tokens in addition to the algorithms already configured on the processor.
	 */
	public void install(ConfigurableJWTProcessor<SecurityContext> processor) {
		var delegate = processor.getJWSKeySelector();
		processor.setJWSKeySelector((JWSKeySelector<SecurityContext>) (header, context) ->
			ALGORITHMS.containsKey(header.getAlgorithm()) ? select(header) : delegate.selectJWSKeys(header, context));
		processor.setJWSVerifierFactory(new VerifierFactory());
	}

	List<Key> select(JWSHeader header) throws KeySourceException {
		var match = match(keys(false), header);
		if (match.isEmpty()) match = match(keys(true), header);
		return match;
	}

	private static List<Key> match(List<AkpKey> keys, JWSHeader header) {
		return keys.stream()
			.filter(k -> k.alg.equals(header.getAlgorithm()))
			.filter(k -> header.getKeyID() == null || header.getKeyID().equals(k.kid))
			.map(k -> (Key) k.key)
			.toList();
	}

	private synchronized List<AkpKey> keys(boolean miss) throws KeySourceException {
		var now = Instant.now();
		if (keys != null && Duration.between(fetched, now).compareTo(miss ? MIN_REFRESH : CACHE_TTL) < 0) return keys;
		if (Duration.between(attempted, now).compareTo(MIN_REFRESH) < 0) {
			if (keys != null) return keys;
			throw new KeySourceException("JWK set from URL " + jwksUri + " unavailable");
		}
		attempted = now;
		try {
			keys = parse(restTemplate.getForObject(jwksUri, String.class));
			fetched = now;
			return keys;
		} catch (RestClientException | ParseException | GeneralSecurityException e) {
			// Keep serving the cached keys during an outage
			if (keys != null) return keys;
			throw new KeySourceException("Couldn't retrieve JWK set from URL: " + e.getMessage(), e);
		}
	}

	static List<AkpKey> parse(String json) throws ParseException, GeneralSecurityException {
		var result = new ArrayList<AkpKey>();
		var jwks = JSONObjectUtils.getJSONObjectArray(JSONObjectUtils.parse(Objects.requireNonNullElse(json, "")), "keys");
		if (jwks == null) throw new ParseException("Missing required \"keys\" member", 0);
		for (var jwk : jwks) {
			if (!"AKP".equals(jwk.get("kty")) || !(jwk.get("alg") instanceof String name)) continue;
			if (jwk.get("use") != null && !"sig".equals(jwk.get("use"))) continue;
			if (jwk.containsKey("key_ops") && !(jwk.get("key_ops") instanceof List<?> ops && ops.contains("verify"))) continue;
			var alg = new JWSAlgorithm(name);
			var params = ALGORITHMS.get(alg);
			if (params == null) continue;
			var pub = JSONObjectUtils.getBase64URL(jwk, "pub");
			if (pub == null || pub.decode().length != params.length) continue;
			result.add(new AkpKey(JSONObjectUtils.getString(jwk, "kid"), alg, publicKey(alg, params, pub.decode())));
		}
		return result;
	}

	/**
	 * Wrap the raw FIPS 204 public key in an X.509 SubjectPublicKeyInfo for the JDK KeyFactory.
	 */
	static PublicKey publicKey(JWSAlgorithm alg, Params params, byte[] pub) throws GeneralSecurityException {
		var bitString = pub.length + 1;
		var total = bitString + 4 + 13;
		var der = new byte[total + 4];
		var prefix = new byte[] {
			0x30, (byte) 0x82, (byte) (total >> 8), (byte) total,
			0x30, 0x0b, 0x06, 0x09, 0x60, (byte) 0x86, 0x48, 0x01, 0x65, 0x03, 0x04, 0x03, params.oid,
			0x03, (byte) 0x82, (byte) (bitString >> 8), (byte) bitString, 0x00 };
		System.arraycopy(prefix, 0, der, 0, prefix.length);
		System.arraycopy(pub, 0, der, prefix.length, pub.length);
		return KeyFactory.getInstance(alg.getName()).generatePublic(new X509EncodedKeySpec(der));
	}

	static class VerifierFactory extends DefaultJWSVerifierFactory {
		@Override
		public JWSVerifier createJWSVerifier(JWSHeader header, Key key) throws JOSEException {
			if (!ALGORITHMS.containsKey(header.getAlgorithm())) return super.createJWSVerifier(header, key);
			if (!(key instanceof PublicKey publicKey)) throw new JOSEException("ML-DSA requires a public key");
			return new Verifier(publicKey);
		}
	}

	record Verifier(PublicKey key) implements JWSVerifier {
		@Override
		public boolean verify(JWSHeader header, byte[] signingInput, Base64URL signature) throws JOSEException {
			// No critical header extensions are supported
			if (header.getCriticalParams() != null && !header.getCriticalParams().isEmpty()) return false;
			try {
				var verifier = Signature.getInstance(header.getAlgorithm().getName());
				verifier.initVerify(key);
				verifier.update(signingInput);
				return verifier.verify(signature.decode());
			} catch (GeneralSecurityException e) {
				throw new JOSEException("ML-DSA verification failed: " + e.getMessage(), e);
			}
		}

		@Override
		public Set<JWSAlgorithm> supportedJWSAlgorithms() {
			return ALGORITHMS.keySet();
		}

		@Override
		public JCAContext getJCAContext() {
			return new JCAContext();
		}
	}
}
