package jasper.util;

import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter;
import org.apache.sshd.common.util.security.SecurityUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PublicKey;

public class Crypto {

	public static KeyPair keyPair(Integer size) throws GeneralSecurityException {
		int bits = size == null ? 4096 : size;
		if (bits < 4096) throw new IllegalArgumentException("RSA keySize must be at least 4096 bits");
		var kpg = SecurityUtils.getKeyPairGenerator("RSA");
		kpg.initialize(bits);
		return kpg.generateKeyPair();
	}

	public static byte[] writeSshPrivateKey(KeyPair keyPair) throws IOException, GeneralSecurityException {
		var out = new ByteArrayOutputStream();
		OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(keyPair, null, null, out);
		return out.toByteArray();
	}

	public static byte[] writeSshPublicKey(PublicKey publicKey, String comment) throws IOException, GeneralSecurityException {
		var out = new ByteArrayOutputStream();
		OpenSSHKeyPairResourceWriter.INSTANCE.writePublicKey(publicKey, comment, out);
		return out.toString().trim().getBytes();
	}
}
