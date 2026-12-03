package jasper.util;

import org.apache.sshd.common.NamedFactory;
import org.apache.sshd.common.config.keys.UnsupportedSshPublicKey;
import org.apache.sshd.common.session.SessionContext;
import org.apache.sshd.common.signature.Signature;
import org.apache.sshd.common.util.buffer.Buffer;
import org.apache.sshd.common.util.buffer.BufferException;
import org.apache.sshd.common.util.buffer.ByteArrayBuffer;
import org.apache.sshd.common.util.buffer.keys.AbstractBufferPublicKeyParser;
import org.apache.sshd.common.util.buffer.keys.BufferPublicKeyParser;
import org.bouncycastle.crypto.digests.SHA512Digest;
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters;
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters;
import org.bouncycastle.crypto.params.ParametersWithContext;
import org.bouncycastle.crypto.params.ParametersWithRandom;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.bouncycastle.crypto.signers.MLDSASigner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.SignatureException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.bouncycastle.crypto.params.MLDSAParameters.ml_dsa_44;

/**
 * The {@code ssh-mldsa44-ed25519} composite (ML-DSA-44 + Ed25519) SSH key type of OpenSSH 10.4+
 * (draft-ietf-sshm-composite-sigs). Apache MINA sshd doesn't support it yet, so this adds
 * key generation, unencrypted OpenSSH private key files, signing and host key verification.
 */
public final class SshMlDsa44Ed25519 {
	private static final Logger logger = LoggerFactory.getLogger(SshMlDsa44Ed25519.class);

	public static final String NAME = "ssh-mldsa44-ed25519";
	private static final int MLDSA_PK = 1312;
	private static final int MLDSA_SIG = 2420;
	private static final int PK = MLDSA_PK + 32;
	private static final int SEED = 32 + 32;
	private static final int SIG = MLDSA_SIG + 64;
	private static final byte[] PREFIX = "CompositeAlgorithmSignatures2025".getBytes(UTF_8);
	private static final byte[] LABEL = "COMPSIG-MLDSA44-Ed25519-SHA512".getBytes(UTF_8);
	private static final byte[] MAGIC = "openssh-key-v1\0".getBytes(UTF_8);
	private static final String BEGIN = "-----BEGIN OPENSSH PRIVATE KEY-----";
	private static final String END = "-----END OPENSSH PRIVATE KEY-----";
	private static final SecureRandom random = new SecureRandom();

	public static final NamedFactory<Signature> SIGNATURE = new NamedFactory<>() {
		@Override
		public String getName() {
			return NAME;
		}

		@Override
		public Signature create() {
			return new CompositeSignature();
		}
	};

	public static final BufferPublicKeyParser<PublicKey> PARSER = new AbstractBufferPublicKeyParser<>(PublicKey.class, NAME) {
		@Override
		public PublicKey getRawPublicKey(String keyType, Buffer buffer) throws GeneralSecurityException {
			return new PublicKey(buffer.getBytes());
		}
	};

	private static final boolean REGISTERED = register();

	/**
	 * MINA parses host keys and SSH_MSG_USERAUTH_PK_OK replies with the static
	 * {@link BufferPublicKeyParser#DEFAULT}, which has no registry. Wrap one of its
	 * aggregated parsers so it also accepts this key type.
	 */
	@SuppressWarnings("unchecked")
	private static boolean register() {
		var parser = BufferPublicKeyParser.DEFAULT;
		if (parser.isKeyTypeSupported(NAME)) return true;
		try {
			for (var field : parser.getClass().getDeclaredFields()) {
				if (!Collection.class.isAssignableFrom(field.getType())) continue;
				field.setAccessible(true);
				// Arrays.asList backed by an AbstractBufferPublicKeyParser[]
				var parsers = (List<AbstractBufferPublicKeyParser<? extends java.security.PublicKey>>) field.get(parser);
				var first = parsers.getFirst();
				parsers.set(0, new AbstractBufferPublicKeyParser<>(java.security.PublicKey.class,
					Stream.concat(first.getSupportedKeyTypes().stream(), Stream.of(NAME)).toList()) {
					@Override
					public java.security.PublicKey getRawPublicKey(String keyType, Buffer buffer) throws GeneralSecurityException {
						return NAME.equals(keyType) ? PARSER.getRawPublicKey(keyType, buffer) : first.getRawPublicKey(keyType, buffer);
					}
				});
				return parser.isKeyTypeSupported(NAME);
			}
		} catch (Exception e) {
			logger.warn("Could not register {} host keys", NAME, e);
		}
		return false;
	}

	/**
	 * @return true if MINA can parse {@code ssh-mldsa44-ed25519} host keys
	 */
	public static boolean registered() {
		return REGISTERED;
	}

	public static KeyPair generate() throws GeneralSecurityException {
		var seed = new byte[SEED];
		random.nextBytes(seed);
		return keyPair(seed);
	}

	public static KeyPair keyPair(byte[] seed) throws GeneralSecurityException {
		if (seed.length != SEED) throw new InvalidKeyException("Invalid " + NAME + " private key length " + seed.length);
		var pk = new byte[PK];
		System.arraycopy(mlDsa(seed).getPublicKey(), 0, pk, 0, MLDSA_PK);
		System.arraycopy(ed25519(seed).generatePublicKey().getEncoded(), 0, pk, MLDSA_PK, 32);
		return new KeyPair(new PublicKey(pk), new PrivateKey(seed));
	}

	private static MLDSAPrivateKeyParameters mlDsa(byte[] seed) {
		return new MLDSAPrivateKeyParameters(ml_dsa_44, Arrays.copyOfRange(seed, 0, 32));
	}

	private static Ed25519PrivateKeyParameters ed25519(byte[] seed) {
		return new Ed25519PrivateKeyParameters(seed, 32);
	}

	private static byte[] mPrime(byte[] message) {
		var digest = new SHA512Digest();
		var hash = new byte[digest.getDigestSize()];
		digest.update(message, 0, message.length);
		digest.doFinal(hash, 0);
		var out = new ByteArrayOutputStream();
		out.writeBytes(PREFIX);
		out.writeBytes(LABEL);
		out.write(0); // empty application context
		out.writeBytes(hash);
		return out.toByteArray();
	}

	public static byte[] sign(PrivateKey key, byte[] message) throws GeneralSecurityException {
		var m = mPrime(message);
		var mlDsa = new MLDSASigner();
		mlDsa.init(true, new ParametersWithContext(new ParametersWithRandom(mlDsa(key.seed), random), LABEL));
		mlDsa.update(m, 0, m.length);
		var ed = new Ed25519Signer();
		ed.init(true, ed25519(key.seed));
		ed.update(m, 0, m.length);
		try {
			var sig = Arrays.copyOf(mlDsa.generateSignature(), SIG);
			System.arraycopy(ed.generateSignature(), 0, sig, MLDSA_SIG, 64);
			return sig;
		} catch (Exception e) {
			throw new SignatureException(e);
		}
	}

	public static boolean verify(PublicKey key, byte[] message, byte[] sig) {
		if (sig.length != SIG) return false;
		var m = mPrime(message);
		var mlDsa = new MLDSASigner();
		mlDsa.init(false, new ParametersWithContext(new MLDSAPublicKeyParameters(ml_dsa_44, Arrays.copyOfRange(key.pk, 0, MLDSA_PK)), LABEL));
		mlDsa.update(m, 0, m.length);
		var ed = new Ed25519Signer();
		ed.init(false, new Ed25519PublicKeyParameters(key.pk, MLDSA_PK));
		ed.update(m, 0, m.length);
		// Both must verify; evaluate both to avoid leaking which one failed through timing
		return mlDsa.verifySignature(Arrays.copyOfRange(sig, 0, MLDSA_SIG))
			& ed.verifySignature(Arrays.copyOfRange(sig, MLDSA_SIG, SIG));
	}

	/**
	 * Unencrypted OpenSSH private key file, as written by {@code ssh-keygen -t mldsa44-ed25519 -N ''}.
	 */
	public static byte[] writePrivateKey(KeyPair keyPair, String comment) {
		var pub = (PublicKey) keyPair.getPublic();
		var prv = (PrivateKey) keyPair.getPrivate();
		var check = random.nextInt();
		var p = new ByteArrayBuffer();
		p.putUInt(check & 0xFFFFFFFFL);
		p.putUInt(check & 0xFFFFFFFFL);
		p.putString(NAME);
		p.putBytes(pub.pk);
		p.putBytes(prv.seed);
		p.putString(comment == null ? "" : comment);
		for (byte i = 1; p.available() % 8 != 0; i++) p.putByte(i);
		var b = new ByteArrayBuffer();
		b.putRawBytes(MAGIC);
		b.putString("none");
		b.putString("none");
		b.putBytes(new byte[0]);
		b.putUInt(1);
		b.putBytes(pub.blob());
		b.putBytes(p.getCompactData());
		return (BEGIN + "\n" + Base64.getMimeEncoder(70, "\n".getBytes()).encodeToString(b.getCompactData()) + "\n" + END + "\n").getBytes(UTF_8);
	}

	public static byte[] writePublicKey(PublicKey key, String comment) {
		var line = NAME + " " + Base64.getEncoder().encodeToString(key.blob());
		return (comment == null || comment.isBlank() ? line : line + " " + comment).getBytes(UTF_8);
	}

	/**
	 * Read an OpenSSH private key file containing {@code ssh-mldsa44-ed25519} keys.
	 * @return the key pairs, or null if the file contains other key types
	 */
	public static List<KeyPair> readPrivateKey(byte[] file) throws GeneralSecurityException {
		var text = new String(file, UTF_8).trim();
		if (!text.startsWith(BEGIN) || !text.endsWith(END)) return null;
		try {
			var b = new ByteArrayBuffer(Base64.getMimeDecoder().decode(text.substring(BEGIN.length(), text.length() - END.length())));
			var magic = new byte[MAGIC.length];
			b.getRawBytes(magic);
			if (!Arrays.equals(magic, MAGIC)) return null;
			var cipher = b.getString();
			b.getString(); // kdf
			b.getBytes(); // kdf options
			var n = b.getInt();
			if (n < 1 || n > 16) return null;
			var pubs = new ArrayList<byte[]>();
			for (var i = 0; i < n; i++) {
				var pub = new ByteArrayBuffer(b.getBytes());
				if (!NAME.equals(pub.getString())) return null;
				pubs.add(pub.getBytes());
			}
			if (!"none".equals(cipher)) throw new InvalidKeyException("Encrypted " + NAME + " private keys are not supported");
			var p = new ByteArrayBuffer(b.getBytes());
			if (p.getInt() != p.getInt()) throw new InvalidKeyException("Corrupt " + NAME + " private key");
			var result = new ArrayList<KeyPair>();
			for (var pk : pubs) {
				if (!NAME.equals(p.getString())) throw new InvalidKeyException("Mismatched " + NAME + " private key type");
				var privatePk = p.getBytes();
				var kp = keyPair(p.getBytes());
				p.getString(); // comment
				if (!MessageDigest.isEqual(pk, privatePk) || !MessageDigest.isEqual(pk, ((PublicKey) kp.getPublic()).pk)) {
					throw new InvalidKeyException("Mismatched " + NAME + " public and private key");
				}
				result.add(kp);
			}
			return result;
		} catch (IllegalArgumentException | IndexOutOfBoundsException | BufferException e) {
			throw new InvalidKeyException("Invalid " + NAME + " private key", e);
		}
	}

	public static class PublicKey extends UnsupportedSshPublicKey {
		private final byte[] pk;

		public PublicKey(byte[] pk) throws InvalidKeyException {
			super(NAME, string(pk));
			if (pk.length != PK) throw new InvalidKeyException("Invalid " + NAME + " public key length " + pk.length);
			this.pk = pk.clone();
		}

		private static byte[] string(byte[] pk) {
			var b = new ByteArrayBuffer();
			b.putBytes(pk);
			return b.getCompactData();
		}

		byte[] blob() {
			var b = new ByteArrayBuffer();
			b.putString(NAME);
			b.putBytes(pk);
			return b.getCompactData();
		}
	}

	public static class PrivateKey implements java.security.PrivateKey {
		private final byte[] seed;

		private PrivateKey(byte[] seed) {
			this.seed = seed.clone();
		}

		@Override
		public String getAlgorithm() {
			return NAME;
		}

		@Override
		public String getFormat() {
			return null;
		}

		@Override
		public byte[] getEncoded() {
			return null;
		}
	}

	private static class CompositeSignature implements Signature {
		private final ByteArrayOutputStream data = new ByteArrayOutputStream();
		private PublicKey publicKey;
		private PrivateKey privateKey;

		@Override
		public String getAlgorithm() {
			return NAME;
		}

		@Override
		public void initVerifier(SessionContext session, java.security.PublicKey key) throws InvalidKeyException {
			if (!(key instanceof PublicKey k)) throw new InvalidKeyException("Not a " + NAME + " public key");
			publicKey = k;
			data.reset();
		}

		@Override
		public void initSigner(SessionContext session, java.security.PrivateKey key) throws InvalidKeyException {
			if (!(key instanceof PrivateKey k)) throw new InvalidKeyException("Not a " + NAME + " private key");
			privateKey = k;
			data.reset();
		}

		@Override
		public void update(SessionContext session, byte[] hash, int off, int len) {
			data.write(hash, off, len);
		}

		@Override
		public boolean verify(SessionContext session, byte[] sig) {
			if (sig.length != SIG) {
				// Encoded as string(NAME) string(sig)
				try {
					var b = new ByteArrayBuffer(sig);
					if (!NAME.equals(b.getString())) return false;
					sig = b.getBytes();
				} catch (BufferException e) {
					return false;
				}
			}
			return SshMlDsa44Ed25519.verify(publicKey, data.toByteArray(), sig);
		}

		@Override
		public byte[] sign(SessionContext session) throws GeneralSecurityException {
			return SshMlDsa44Ed25519.sign(privateKey, data.toByteArray());
		}
	}
}
