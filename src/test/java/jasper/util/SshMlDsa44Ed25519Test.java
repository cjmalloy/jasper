package jasper.util;

import org.apache.sshd.client.SshClient;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.common.session.SessionContext;
import org.apache.sshd.common.util.buffer.ByteArrayBuffer;
import org.apache.sshd.common.util.buffer.keys.BufferPublicKeyParser;
import org.apache.sshd.server.SshServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static jasper.util.Crypto.keyPair;
import static jasper.util.Crypto.readSshPrivateKey;
import static jasper.util.Crypto.writeSshPrivateKey;
import static jasper.util.Crypto.writeSshPublicKey;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SshMlDsa44Ed25519Test {

	@BeforeAll
	static void register() {
		// Register the MINA key parser before any test reads a composite key
		assertThat(SshMlDsa44Ed25519.registered()).isTrue();
	}

	@Test
	void testWriteAndReadKey() throws Exception {
		var kp = keyPair("mldsa44-ed25519", null);

		var file = writeSshPrivateKey(kp);
		var read = readSshPrivateKey("test", file).iterator().next();

		assertThat(new String(file)).startsWith("-----BEGIN OPENSSH PRIVATE KEY-----");
		assertThat(read.getPublic()).isEqualTo(kp.getPublic());
		assertThat(new String(writeSshPublicKey(read.getPublic(), "+user/test")))
			.startsWith("ssh-mldsa44-ed25519 AAAAE3NzaC1tbGRzYTQ0LWVkMjU1MTkAAAVA")
			.endsWith(" +user/test");
		var sig = SshMlDsa44Ed25519.sign((SshMlDsa44Ed25519.PrivateKey) read.getPrivate(), "data".getBytes());
		assertThat(sig).hasSize(2484);
		assertThat(SshMlDsa44Ed25519.verify((SshMlDsa44Ed25519.PublicKey) kp.getPublic(), "data".getBytes(), sig)).isTrue();
	}

	@Test
	void testRejectMismatchedPrivateKey() throws Exception {
		var file = new String(writeSshPrivateKey(keyPair("mldsa44-ed25519", null)));
		var body = file.lines().filter(l -> !l.startsWith("-----")).reduce("", String::concat);
		var bytes = Base64.getDecoder().decode(body);
		bytes[bytes.length - 40] ^= 1; // inside the private seed

		var corrupt = "-----BEGIN OPENSSH PRIVATE KEY-----\n" + Base64.getEncoder().encodeToString(bytes) + "\n-----END OPENSSH PRIVATE KEY-----\n";

		assertThatThrownBy(() -> readSshPrivateKey("test", corrupt.getBytes()))
			.hasMessageContaining("Mismatched");
	}

	@Test
	void testOtherKeysUseMina() throws Exception {
		var kp = keyPair("ed25519", null);

		var read = readSshPrivateKey("test", writeSshPrivateKey(kp)).iterator().next();

		assertThat(KeyUtils.compareKeys(read.getPublic(), kp.getPublic())).isTrue();
	}

	@Test
	void testVerifyOpenSshSignature() throws Exception {
		// ssh-keygen -t mldsa44-ed25519 && printf Jasper | ssh-keygen -Y sign -n jasper (OpenSSH 10.6p2)
		var armored = new String(getClass().getResourceAsStream("/ssh/mldsa44-ed25519.sig").readAllBytes(), UTF_8);
		var sshsig = new ByteArrayBuffer(Base64.getMimeDecoder().decode(armored.replaceAll("-----[A-Z ]+-----", "")));
		var magic = new byte[6];
		sshsig.getRawBytes(magic);
		assertThat(new String(magic)).isEqualTo("SSHSIG");
		assertThat(sshsig.getInt()).isEqualTo(1);
		var publicKey = sshsig.getPublicKey();
		var namespace = sshsig.getString();
		var reserved = sshsig.getString();
		var hashAlg = sshsig.getString();
		var signature = sshsig.getBytes();
		var signed = new ByteArrayBuffer();
		signed.putRawBytes(magic);
		signed.putString(namespace);
		signed.putString(reserved);
		signed.putString(hashAlg);
		signed.putBytes(MessageDigest.getInstance("SHA-512").digest("Jasper".getBytes()));

		var verifier = SshMlDsa44Ed25519.SIGNATURE.create();
		verifier.initVerifier(null, publicKey);
		verifier.update(null, signed.getCompactData());

		assertThat(KeyUtils.getFingerPrint(publicKey)).isEqualTo("SHA256:XWhEjrtZzSt9S3BRam4AqhfY1pH3vg6RP9RBNPteQUc");
		assertThat(hashAlg).isEqualTo("sha512");
		assertThat(verifier.verify(null, signature)).isTrue();
		signature[signature.length - 1] ^= 1;
		verifier.initVerifier(null, publicKey);
		verifier.update(null, signed.getCompactData());
		assertThat(verifier.verify(null, signature)).isFalse();
	}

	@Test
	void testMinaParsesHostKeys() throws Exception {
		var kp = keyPair("mldsa44-ed25519", null);
		var blob = new ByteArrayBuffer();
		blob.putPublicKey(kp.getPublic());

		assertThat(SshMlDsa44Ed25519.registered()).isTrue();
		assertThat(BufferPublicKeyParser.DEFAULT.isKeyTypeSupported("ssh-rsa")).isTrue();
		assertThat(blob.getPublicKey()).isEqualTo(kp.getPublic());
	}

	@Test
	void testMinaSession() throws Exception {
		var hostKey = keyPair("mldsa44-ed25519", null);
		var userKey = keyPair("mldsa44-ed25519", null);
		var server = SshServer.setUpDefaultServer();
		server.setHost("127.0.0.1");
		server.setPort(0);
		server.setSignatureFactories(List.of(SshMlDsa44Ed25519.SIGNATURE));
		server.setKeyPairProvider(new KeyPairProvider() {
			@Override
			public Iterable<KeyPair> loadKeys(SessionContext session) {
				return List.of(hostKey);
			}

			@Override
			public Iterable<String> getKeyTypes(SessionContext session) {
				return List.of(SshMlDsa44Ed25519.NAME);
			}

			@Override
			public KeyPair loadKey(SessionContext session, String type) {
				return hostKey;
			}
		});
		server.setPublickeyAuthenticator((username, key, session) -> key.equals(userKey.getPublic()));
		server.start();
		var client = SshClient.setUpDefaultClient();
		client.setSignatureFactories(Stream.concat(client.getSignatureFactories().stream(), Stream.of(SshMlDsa44Ed25519.SIGNATURE)).toList());
		var hostKeys = new KeyPair[1];
		client.setServerKeyVerifier((session, address, key) -> {
			hostKeys[0] = new KeyPair(key, null);
			return true;
		});
		client.start();
		try (var session = client.connect("test", "127.0.0.1", server.getPort()).verify(10, TimeUnit.SECONDS).getSession()) {
			readSshPrivateKey("test", writeSshPrivateKey(userKey)).forEach(session::addPublicKeyIdentity);

			session.auth().verify(10, TimeUnit.SECONDS);

			assertThat(session.isAuthenticated()).isTrue();
			assertThat(KeyUtils.getFingerPrint(hostKeys[0].getPublic())).isEqualTo(KeyUtils.getFingerPrint(hostKey.getPublic()));
		} finally {
			client.stop();
			server.stop();
		}
	}

	@Test
	void testRejectsWrongSignatureLength() throws Exception {
		var kp = keyPair("mldsa44-ed25519", null);
		var sig = SshMlDsa44Ed25519.sign((SshMlDsa44Ed25519.PrivateKey) kp.getPrivate(), "data".getBytes());

		assertThat(SshMlDsa44Ed25519.verify((SshMlDsa44Ed25519.PublicKey) kp.getPublic(), "data".getBytes(), Arrays.copyOf(sig, 2483))).isFalse();
	}
}
