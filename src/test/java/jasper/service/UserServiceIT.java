package jasper.service;

import jakarta.validation.ConstraintViolationException;
import jasper.IntegrationTest;
import jasper.component.ConfigCache;
import jasper.domain.External;
import jasper.domain.User;
import jasper.domain.User_;
import jasper.errors.InvalidQueryException;
import jasper.errors.NotFoundException;
import jasper.repository.TemplateRepository;
import jasper.repository.UserRepository;
import jasper.repository.filter.TagFilter;
import jasper.repository.spec.SortSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.test.context.support.WithMockUser;

import java.io.ByteArrayInputStream;
import java.security.KeyPair;
import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static jasper.util.Crypto.writeSshPublicKey;
import static org.apache.sshd.common.NamedResource.ofName;
import static org.apache.sshd.common.util.security.SecurityUtils.loadKeyPairIdentities;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.data.domain.Sort.by;

@WithMockUser("+user/tester")
@IntegrationTest
public class UserServiceIT {

	@Autowired
	UserService userService;

	@Autowired
	UserRepository userRepository;

	@Autowired
	TemplateRepository templateRepository;

	@Autowired
	ConfigCache configCache;

	@BeforeEach
	void init() {
		userRepository.deleteAll();
		configCache.clearUserCache();
		configCache.clearPluginCache();
		configCache.clearTemplateCache();
	}

	@Test
	void testCreateUser() {
		var user = new User();
		user.setTag("+user/tester");
		user.setName("Custom");

		userService.create(user);

		assertThat(userRepository.existsByQualifiedTag("+user/tester"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("+user/tester").get();
		assertThat(fetched.getTag())
			.isEqualTo("+user/tester");
		assertThat(fetched.getName())
			.isEqualTo("Custom");
	}

	KeyPair keygen() throws Exception {
		var user = new User();
		user.setTag("+user/tester");
		userService.create(user);

		userService.keygen("+user/tester");

		var fetched = userRepository.findOneByQualifiedTag("+user/tester").get();
		assertThat(new String(fetched.getKey()))
			.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----");
		var keyPair = loadKeyPairIdentities(null, ofName("+user/tester"), new ByteArrayInputStream(fetched.getKey()), null).iterator().next();
		assertThat(fetched.getPubKey())
			.isEqualTo(writeSshPublicKey(keyPair.getPublic(), "+user/tester"));
		assertThat(new String(fetched.getPubKey()))
			.endsWith(" +user/tester");
		return keyPair;
	}

	void withServerKeyConfig(String keyType, Integer keySize, ThrowingRunnable test) throws Exception {
		configCache.init();
		var template = templateRepository.findByTemplateAndOrigin("_config/server", "").orElseThrow();
		var original = template.getConfig().deepCopy();
		try {
			template.getConfig().put("keyType", keyType);
			if (keySize != null) template.getConfig().put("keySize", keySize);
			templateRepository.save(template);
			configCache.clearTemplateCache();
			test.run();
		} finally {
			template.setConfig(original);
			templateRepository.save(template);
			configCache.clearTemplateCache();
		}
	}

	interface ThrowingRunnable {
		void run() throws Exception;
	}

	static int bits(PublicKey key) {
		if (key instanceof RSAPublicKey rsa) return rsa.getModulus().bitLength();
		if (key instanceof ECPublicKey ec) return ec.getParams().getCurve().getField().getFieldSize();
		return 256;
	}

	@Test
	void testKeygenDefaultRsa4096() throws Exception {
		var keyPair = keygen();

		var pubKey = new String(userRepository.findOneByQualifiedTag("+user/tester").get().getPubKey());
		assertThat(pubKey).startsWith("ssh-rsa ");
		assertThat(bits(keyPair.getPublic())).isEqualTo(4096);
	}

	static Stream<Arguments> keyTypes() {
		return Stream.of(
			Arguments.of("ed25519", null, "ssh-ed25519 ", 256),
			Arguments.of("ed25519", 4096, "ssh-ed25519 ", 256),
			Arguments.of("ecdsa", null, "ecdsa-sha2-nistp256 ", 256),
			Arguments.of("ecdsa", 256, "ecdsa-sha2-nistp256 ", 256),
			Arguments.of("ecdsa", 384, "ecdsa-sha2-nistp384 ", 384),
			Arguments.of("ecdsa", 521, "ecdsa-sha2-nistp521 ", 521),
			Arguments.of("rsa", null, "ssh-rsa ", 4096),
			Arguments.of("rsa", 2048, "ssh-rsa ", 2048),
			Arguments.of("rsa", 3072, "ssh-rsa ", 3072));
	}

	@ParameterizedTest
	@MethodSource("keyTypes")
	void testKeygenServerConfigKeyType(String keyType, Integer keySize, String prefix, int bits) throws Exception {
		withServerKeyConfig(keyType, keySize, () -> {
			var keyPair = keygen();

			var pubKey = new String(userRepository.findOneByQualifiedTag("+user/tester").get().getPubKey());
			assertThat(pubKey).startsWith(prefix);
			assertThat(bits(keyPair.getPublic())).isEqualTo(bits);
		});
	}

	@Test
	void testKeygenUnsupportedKeyType() throws Exception {
		withServerKeyConfig("dsa", null, () -> {
			var user = new User();
			user.setTag("+user/tester");
			userService.create(user);

			assertThatThrownBy(() -> userService.keygen("+user/tester"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("dsa");
			assertThat(userRepository.findOneByQualifiedTag("+user/tester").get().getKey()).isNull();
		});
	}

	@Test
	void testCreateUserFailed() {
		var user = new User();
		user.setTag("+user/other");
		user.setName("Custom");

		assertThatThrownBy(() -> userService.create(user))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(userRepository.existsByQualifiedTag("+user/tester"))
			.isFalse();
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "MOD")
	void testModCreateUser() {
		var user = new User();
		user.setTag("+user/other");
		user.setName("Custom");

		userService.create(user);

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("+user/other").get();
		assertThat(fetched.getTag())
			.isEqualTo("+user/other");
		assertThat(fetched.getName())
			.isEqualTo("Custom");
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "MOD")
	void testModCreateUserWithTags() {
		var user = new User();
		user.setTag("+user/other");
		user.setName("Custom");
		user.setReadAccess(List.of("custom"));
		user.setWriteAccess(List.of("custom"));

		userService.create(user);

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("+user/other").get();
		assertThat(fetched.getTag())
			.isEqualTo("+user/other");
		assertThat(fetched.getName())
			.isEqualTo("Custom");
		assertThat(fetched.getReadAccess())
			.containsExactly("custom");
		assertThat(fetched.getWriteAccess())
			.containsExactly("custom");
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "MOD")
	void testModCreateUserWithNotTagSelectorsFailed() {
		var user = new User();
		user.setTag("+user/other");
		user.setWriteAccess(List.of("!@excluded"));

		assertThatThrownBy(() -> userService.create(user))
			.isInstanceOf(ConstraintViolationException.class);
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "MOD")
	void testModCreateUserWithPrivateTags() {
		var user = new User();
		user.setTag("+user/other");
		user.setName("Custom");
		user.setReadAccess(List.of("_custom"));
		user.setWriteAccess(List.of("_custom"));

		userService.create(user);

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("+user/other").get();
		assertThat(fetched.getTag())
			.isEqualTo("+user/other");
		assertThat(fetched.getName())
			.isEqualTo("Custom");
		assertThat(fetched.getReadAccess())
			.containsExactly("_custom");
		assertThat(fetched.getWriteAccess())
			.containsExactly("_custom");
	}

	@Test
	void testCreateUserWithTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("+custom", "+user/other"));
		user.setWriteAccess(List.of("+custom", "+user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("+user/other");
		other.setName("Custom");
		other.setReadAccess(List.of("+custom"));
		other.setWriteAccess(List.of("+custom"));

		userService.create(other);

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("+user/other").get();
		assertThat(fetched.getTag())
			.isEqualTo("+user/other");
		assertThat(fetched.getName())
			.isEqualTo("Custom");
		assertThat(fetched.getReadAccess())
			.containsExactly("+custom");
		assertThat(fetched.getWriteAccess())
			.containsExactly("+custom");
	}

	@Test
	void testCreateUserWithPrivateTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("_secret", "+user/other"));
		user.setWriteAccess(List.of("_secret", "+user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("+user/other");
		other.setName("Custom");
		other.setReadAccess(List.of("_secret"));
		other.setWriteAccess(List.of("_secret"));

		userService.create(other);

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("+user/other").get();
		assertThat(fetched.getTag())
			.isEqualTo("+user/other");
		assertThat(fetched.getName())
			.isEqualTo("Custom");
		assertThat(fetched.getReadAccess())
			.containsExactly("_secret");
		assertThat(fetched.getWriteAccess())
			.containsExactly("_secret");
	}

	@Test
	void testCreateUserWithTagsFailed() {
		var other = new User();
		other.setTag("+user/other");
		other.setName("Custom");
		other.setReadAccess(List.of("custom"));
		other.setWriteAccess(List.of("custom"));

		assertThatThrownBy(() -> userService.create(other))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isFalse();
	}

	@Test
	void testCreateUserWithPrivateTagsFailed() {
		var other = new User();
		other.setTag("+user/other");
		other.setName("Custom");
		other.setReadAccess(List.of("_custom"));
		other.setWriteAccess(List.of("_custom"));

		assertThatThrownBy(() -> userService.create(other))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isFalse();
	}

	@Test
	void testReadNonExistentUser() {
		assertThatThrownBy(() -> userService.get("+user/other"))
			.isInstanceOf(NotFoundException.class);
	}

	@Test
	void testReadNonExistentPrivateUser() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("_user/other"));
		userRepository.save(user);

		assertThatThrownBy(() -> userService.get("_user/other"))
			.isInstanceOf(NotFoundException.class);
	}

	@Test
	void testReadPrivateUserDenied() {
		assertThatThrownBy(() -> userService.get("_user/other"))
			.isInstanceOf(AccessDeniedException.class);
	}

	@Test
	void testReadPublicUser() {
		var user = new User();
		user.setTag("+user/other");
		user.setName("Custom");
		userRepository.save(user);

		var fetched = userService.get("+user/other");

		assertThat(fetched.getTag())
			.isEqualTo("+user/other");
		assertThat(fetched.getName())
			.isEqualTo("Custom");
	}

	@Test
	void testReadUser() {
		var user = new User();
		user.setTag("+user/other");
		user.setName("Custom");
		userRepository.save(user);

		var fetched = userService.get("+user/other");

		assertThat(fetched.getTag())
			.isEqualTo("+user/other");
		assertThat(fetched.getName())
			.isEqualTo("Custom");
	}

	@Test
	void testReadUserSelf() {
		var user = new User();
		user.setTag("+user/tester");
		user.setName("Custom");
		userRepository.save(user);

		var fetched = userService.get("+user/tester");

		assertThat(fetched.getTag())
			.isEqualTo("+user/tester");
		assertThat(fetched.getName())
			.isEqualTo("Custom");
	}

	@Test
	void testReadPrivateUserFailed() {
		var user = new User();
		user.setTag("_user/other");
		user.setName("Secret");
		userRepository.save(user);

		assertThatThrownBy(() -> userService.get("_user/other"))
			.isInstanceOf(AccessDeniedException.class);
	}

	@Test
	void testReadPrivateOtherUser() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("_user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("_user/other");
		other.setName("Secret");
		userRepository.save(other);

		var fetched = userService.get("_user/other");

		assertThat(fetched.getTag())
			.isEqualTo("_user/other");
		assertThat(fetched.getName())
			.isEqualTo("Secret");
	}

	@Test
	@WithMockUser("_user/tester")
	void testReadPrivateUser() {
		var user = new User();
		user.setTag("_user/tester");
		user.setName("Secret");
		userRepository.save(user);

		var fetched = userService.get("_user/tester");

		assertThat(fetched.getTag())
			.isEqualTo("_user/tester");
		assertThat(fetched.getName())
			.isEqualTo("Secret");
	}

	@Test
	void testReadPrivateUserUserFailed() {
		var user = new User();
		user.setTag("_user/other");
		user.setName("Secret");
		userRepository.save(user);

		assertThatThrownBy(() -> userService.get("_user/other"))
			.isInstanceOf(AccessDeniedException.class);
	}

	@Test
	void testReadOtherUserWithAllOriginSelector() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("_user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("_user/other");
		other.setName("Secret");
		userRepository.save(other);

		var fetched = userService.get("_user/other");

		assertThat(fetched.getTag())
			.isEqualTo("_user/other");
		assertThat(fetched.getName())
			.isEqualTo("Secret");
	}

	@Test
	void testPagePublicUser() {
		var user = new User();
		user.setTag("+user/other");
		user.setName("Custom");
		userRepository.save(user);

		var page = userService.page(
			TagFilter.builder().build(),
			PageRequest.of(0, 10, by(User_.TAG)));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
		assertThat(page.getContent().get(0).getTag())
			.isEqualTo("+user/other");
		assertThat(page.getContent().get(0).getName())
			.isEqualTo("Custom");
	}

	@Test
	void testPagePrivateTagHidden() {
		var user = new User();
		user.setTag("_user/other");
		user.setName("Secret");
		userRepository.save(user);

		var page = userService.page(
			TagFilter.builder().build(),
			PageRequest.of(0, 10, by(User_.TAG)));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testPagePrivateUser() {
		var user = new User();
		user.setTag("+user/tester");
		user.setName("Custom");
		user.setReadAccess(List.of("_user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("_user/other");
		other.setName("Secret");
		userRepository.save(other);

		var page = userService.page(
			TagFilter.builder().build(),
			PageRequest.of(0, 10, by(User_.TAG)));

		assertThat(page.getTotalElements())
			.isEqualTo(2);
		assertThat(page.getContent().get(0).getTag())
			.isIn("+user/tester", "_user/other");
		assertThat(page.getContent().get(0).getName())
			.isIn("Custom", "Secret");
		assertThat(page.getContent().get(1).getTag())
			.isIn("+user/tester", "_user/other");
		assertThat(page.getContent().get(1).getName())
			.isIn("Custom", "Secret");
	}

	@Test
	void testPagePrivateUserWithoutHiddenTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setName("Custom");
		user.setReadAccess(List.of("_user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("_user/other");
		other.setName("Secret");
		other.setReadAccess(List.of("custom", "_secret"));
		other.setWriteAccess(List.of("custom", "_secret"));
		userRepository.save(other);

		var page = userService.page(
			TagFilter.builder().build(),
			PageRequest.of(0, 10, by(User_.TAG)));

		assertThat(page.getTotalElements())
			.isEqualTo(2);
		var otherUser = page.getContent().stream()
			.filter(u -> "_user/other".equals(u.getTag()))
			.findFirst().orElseThrow();
		assertThat(otherUser.getName())
			.isEqualTo("Secret");
		assertThat(otherUser.getReadAccess())
			.containsExactly("custom");
		assertThat(otherUser.getWriteAccess())
			.containsExactly("custom");
	}

	@Test
	void testPagePrivateUserWithHiddenTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setName("Custom");
		user.setReadAccess(List.of("_secret", "_user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("_user/other");
		other.setName("Secret");
		other.setReadAccess(List.of("_secret"));
		other.setWriteAccess(List.of("_secret"));
		userRepository.save(other);

		var page = userService.page(
			TagFilter.builder().build(),
			PageRequest.of(0, 10, by(User_.TAG)));

		assertThat(page.getTotalElements())
			.isEqualTo(2);
		var otherUser = page.getContent().stream()
			.filter(u -> "_user/other".equals(u.getTag()))
			.findFirst().orElseThrow();
		assertThat(otherUser.getName())
			.isEqualTo("Secret");
		assertThat(otherUser.getReadAccess())
			.containsExactly("_secret");
		assertThat(otherUser.getWriteAccess())
			.containsExactly("_secret");
	}

	@Test
	@WithMockUser("_user/tester")
	void testPagePrivateUserUser() {
		var user = new User();
		user.setTag("_user/tester");
		user.setName("Secret");
		userRepository.save(user);

		var page = userService.page(
			TagFilter.builder().build(),
			PageRequest.of(0, 10, by(User_.TAG)));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
		assertThat(page.getContent().get(0).getTag())
			.isEqualTo("_user/tester");
		assertThat(page.getContent().get(0).getName())
			.isEqualTo("Secret");
	}

	@Test
	@WithMockUser("_user/tester")
	void testPagePrivateUserUserFailed() {
		var user = new User();
		user.setTag("_user/other");
		user.setName("Secret");
		userRepository.save(user);

		var page = userService.page(
			TagFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testPageUserUser() {
		var user = new User();
		user.setTag("+user/tester");
		user.setName("Secret");
		userRepository.save(user);

		var page = userService.page(
			TagFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
		assertThat(page.getContent().get(0).getTag())
			.isEqualTo("+user/tester");
		assertThat(page.getContent().get(0).getName())
			.isEqualTo("Secret");
	}

	User user(String tag) {
		var u = new User();
		u.setTag(tag);
		userRepository.save(u);
		return u;
	}

	@Test
	void testGetPageRefWithQuery() {
		user("+user/public");
		user("+user/custom");
		user("+user/extra");

		var page = userService.page(
			TagFilter
				.builder()
				.query("+user/custom")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	@Test
	void testGetEmptyPageRefWithEmptyQuery() {
		user("+user/custom");
		user("+user/extra");

		var page = userService.page(
			TagFilter
				.builder()
				.query("!@*")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testGetEmptyPageRefWithEmptyQueryRoot() {
		user("+user");
		user("+user/custom");
		user("+user/extra");

		var page = userService.page(
			TagFilter
				.builder()
				.query("!@*")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testGetPageWithNotQueryRef() {
		user("+user/test");

		var page = userService.page(
			TagFilter
				.builder()
				.query("!+user/test")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testGetPageWithNotQueryFoundRef() {
		user("+user/public");

		var page = userService.page(
			TagFilter
				.builder()
				.query("!+user/test")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	@Test
	void testUpdateOtherUserWithoutRemovingHiddenTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setWriteAccess(List.of("+user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("+user/other");
		other.setName("First");
		other.setReadAccess(List.of("_secret"));
		other.setModified(Instant.now());
		userRepository.save(other);
		var updated = new User();
		updated.setTag("+user/other");
		updated.setName("Second");
		updated.setModified(other.getModified());

		userService.update(updated);

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("+user/other").get();
		assertThat(fetched.getTag())
			.isEqualTo("+user/other");
		assertThat(fetched.getName())
			.isEqualTo("Second");
		assertThat(fetched.getReadAccess())
			.containsExactly("_secret");
	}

	@Test
	void testUpdateOtherUserAddingTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setWriteAccess(List.of("+user/other", "+custom"));
		userRepository.save(user);
		var other = new User();
		other.setTag("+user/other");
		other.setName("First");
		other.setReadAccess(List.of("_secret"));
		other.setModified(Instant.now());
		userRepository.save(other);
		var updated = new User();
		updated.setTag("+user/other");
		updated.setName("Second");
		updated.setReadAccess(new ArrayList<>(List.of("+custom")));
		updated.setModified(other.getModified());

		userService.update(updated);

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("+user/other").get();
		assertThat(fetched.getTag())
			.isEqualTo("+user/other");
		assertThat(fetched.getName())
			.isEqualTo("Second");
		assertThat(fetched.getReadAccess())
			.contains("+custom", "_secret");
	}

	@Test
	void testUpdateOtherUser() {
		var user = new User();
		user.setTag("+user/tester");
		user.setWriteAccess(List.of("+user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("+user/other");
		other.setName("First");
		other.setModified(Instant.now());
		userRepository.save(other);
		var updated = new User();
		updated.setTag("+user/other");
		updated.setName("Second");
		updated.setModified(other.getModified());

		userService.update(updated);

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("+user/other").get();
		assertThat(fetched.getTag())
			.isEqualTo("+user/other");
		assertThat(fetched.getName())
			.isEqualTo("Second");
	}

	@Test
	void testUpdateOtherUserFailed() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("+user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("+user/other");
		other.setName("First");
		userRepository.save(other);
		var updated = new User();
		updated.setTag("+user/other");
		updated.setName("Second");

		assertThatThrownBy(() -> userService.update(updated))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("+user/other").get();
		assertThat(fetched.getTag())
			.isEqualTo("+user/other");
		assertThat(fetched.getName())
			.isEqualTo("First");
	}

	@Test
	void testUpdateUser() {
		var user = new User();
		user.setTag("+user/tester");
		user.setName("First");
		user.setModified(Instant.now());
		userRepository.save(user);
		var updated = new User();
		updated.setTag("+user/tester");
		updated.setName("Second");
		updated.setModified(user.getModified());

		userService.update(updated);

		assertThat(userRepository.existsByQualifiedTag("+user/tester"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("+user/tester").get();
		assertThat(fetched.getTag())
			.isEqualTo("+user/tester");
		assertThat(fetched.getName())
			.isEqualTo("Second");
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "USER")
	void testUpdateOwnAuthorizedKeysWithUserRole() {
		var user = new User();
		user.setTag("+user/tester");
		user.setRole("ROLE_USER");
		userRepository.save(user);
		var updated = new User();
		updated.setTag("+user/tester");
		updated.setRole("ROLE_USER");
		updated.setAuthorizedKeys("ssh-ed25519 test-key");
		updated.setModified(user.getModified());

		userService.update(updated);

		var existing = userRepository.findOneByQualifiedTag("+user/tester");
		assertThat(existing).isPresent();
		assertThat(existing.get().getAuthorizedKeys()).isEqualTo("ssh-ed25519 test-key");
	}

	@Test
	void testUpdateUserFailed() {
		var user = new User();
		user.setTag("+user/other");
		user.setName("First");
		userRepository.save(user);
		var updated = new User();
		updated.setTag("+user/other");
		updated.setName("Second");

		assertThatThrownBy(() -> userService.update(updated))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("+user/other").get();
		assertThat(fetched.getTag())
			.isEqualTo("+user/other");
		assertThat(fetched.getName())
			.isEqualTo("First");
	}

	@Test
	void testUpdatePrivateUser() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("_user/other"));
		user.setWriteAccess(List.of("_user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("_user/other");
		other.setName("First");
		other.setModified(Instant.now());
		userRepository.save(other);
		var updated = new User();
		updated.setTag("_user/other");
		updated.setName("Second");
		updated.setModified(other.getModified());

		userService.update(updated);

		assertThat(userRepository.existsByQualifiedTag("_user/other"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("_user/other").get();
		assertThat(fetched.getTag())
			.isEqualTo("_user/other");
		assertThat(fetched.getName())
			.isEqualTo("Second");
	}

	@Test
	void testUpdatePrivateUserFailed() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("_user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("_user/other");
		other.setName("First");
		userRepository.save(other);
		var updated = new User();
		updated.setTag("_user/other");
		updated.setName("Second");

		assertThatThrownBy(() -> userService.update(updated))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(userRepository.existsByQualifiedTag("_user/other"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("_user/other").get();
		assertThat(fetched.getTag())
			.isEqualTo("_user/other");
		assertThat(fetched.getName())
			.isEqualTo("First");
	}

	@Test
	void testDeleteUser() {
		var user = new User();
		user.setTag("+user/tester");
		user.setWriteAccess(List.of("+user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("+user/other");
		other.setName("First");
		userRepository.save(other);

		userService.delete("+user/other");

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isFalse();
	}

	@Test
	void testDeleteUserFailed() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("+user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("+user/other");
		other.setName("First");
		userRepository.save(other);

		assertThatThrownBy(() -> userService.delete("+user/other"))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("+user/other").get();
		assertThat(fetched.getTag())
			.isEqualTo("+user/other");
		assertThat(fetched.getName())
			.isEqualTo("First");
	}

	@Test
	void testDeletePrivateUser() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("+user/other"));
		user.setWriteAccess(List.of("+user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("+user/other");
		other.setName("First");
		userRepository.save(other);

		userService.delete("+user/other");

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isFalse();
	}

	@Test
	void testDeletePrivateUserFailed() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("_user/other"));
		userRepository.save(user);
		var other = new User();
		other.setTag("_user/other");
		other.setName("First");
		userRepository.save(other);

		assertThatThrownBy(() -> userService.delete("_user/other"))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(userRepository.existsByQualifiedTag("_user/other"))
			.isTrue();
		var fetched = userRepository.findOneByQualifiedTag("_user/other").get();
		assertThat(fetched.getTag())
			.isEqualTo("_user/other");
		assertThat(fetched.getName())
			.isEqualTo("First");
	}

	@Test
	void testApplySortingSpec_WithNoSort() {
		// Create test User entities
		var user1 = new User();
		user1.setTag("+user/test1");
		user1.setName("Test1");
		userRepository.save(user1);
		var user2 = new User();
		user2.setTag("+user/test2");
		user2.setName("Test2");
		userRepository.save(user2);

		var spec = SortSpec.<User>sortTags(
			TagFilter.builder().build().spec(),
			PageRequest.of(0, 10), "external");

		// Execute query to verify no exceptions
		var result = userRepository.findAll(spec, PageRequest.of(0, 10));
		// Use isGreaterThanOrEqualTo to allow for potential test pollution from other tests
		assertThat(result.getContent().size()).isGreaterThanOrEqualTo(2);
	}

	@Test
	void testApplySortingSpec_WithExternalSort() {
		// Create User entities with external->ids arrays
		var user1 = new User();
		user1.setTag("+user/test1");
		user1.setName("Test1");
		user1.setExternal(jasper.domain.External.builder().ids(List.of("alpha", "other")).build());
		userRepository.save(user1);

		var user2 = new User();
		user2.setTag("+user/test2");
		user2.setName("Test2");
		user2.setExternal(jasper.domain.External.builder().ids(List.of("beta", "other")).build());
		userRepository.save(user2);

		var pageable = PageRequest.of(0, 10, by("external->ids[0]"));
		var spec = SortSpec.<User>sortTags(
			TagFilter.builder().build().spec(),
			pageable, "external");

		// Execute query to verify array index sorting works
		var result = userRepository.findAll(spec, PageRequest.of(0, 10));
		assertThat(result.getContent()).hasSize(2);
		// Verify ascending order by first element (alpha before beta)
		assertThat(result.getContent().get(0).getTag()).isEqualTo("+user/test1");
		assertThat(result.getContent().get(1).getTag()).isEqualTo("+user/test2");
	}

	@Test
	void testApplySortingSpec_WithLenSort() {
		// Create users with different array lengths in external->ids field
		var user1 = new User();
		user1.setTag("+user/len1");
		user1.setOrigin("");
		// Use JsonNode to set external with ids array
		var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
		try {
			// user1 has 3 ids
			user1.setExternal(mapper.readValue("{\"ids\": [\"a\", \"b\", \"c\"]}", External.class));
		} catch (Exception e) { throw new RuntimeException(e); }
		userRepository.save(user1);

		var user2 = new User();
		user2.setTag("+user/len2");
		user2.setOrigin("");
		try {
			// user2 has 1 id
			user2.setExternal(mapper.readValue("{\"ids\": [\"x\"]}", External.class));
		} catch (Exception e) { throw new RuntimeException(e); }
		userRepository.save(user2);

		// Sort by external->ids:len ascending (1 element should come before 3 elements)
		var pageable = PageRequest.of(0, 10, by("external->ids:len"));
		var spec = SortSpec.<User>sortTags(
			TagFilter.builder().build().spec(),
			pageable, "external");
		var result = userRepository.findAll(spec, PageRequest.of(0, 10));

		// Should have at least our 2 test users
		assertThat(result.getContent().size()).isGreaterThanOrEqualTo(2);

		// Find our test users in the results and verify sorting order
		var len1Index = -1;
		var len2Index = -1;
		for (int i = 0; i < result.getContent().size(); i++) {
			var tag = result.getContent().get(i).getTag();
			if ("+user/len1".equals(tag)) len1Index = i;
			if ("+user/len2".equals(tag)) len2Index = i;
		}
		// Verify both users were found and user2 (1 element) comes before user1 (3 elements)
		assertThat(len1Index).isGreaterThan(-1);
		assertThat(len2Index).isGreaterThan(-1);
		assertThat(len2Index).isLessThan(len1Index);
	}

	User userWithIds(String tag, String... ids) {
		var user = new User();
		user.setTag(tag);
		if (ids.length > 0) user.setExternal(External.builder().ids(List.of(ids)).build());
		return userRepository.save(user);
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "MOD")
	void testConfigValueFilter() {
		userWithIds("+user/a", "1");
		userWithIds("+user/b", "1", "2");
		userWithIds("+user/c");

		assertThat(userService.page(TagFilter.builder().filter(List.of("external->ids:len/after/1")).build(), PageRequest.of(0, 10, by(User_.TAG))).getContent())
			.extracting(u -> u.getTag())
			.containsExactly("+user/b");
		assertThat(userService.page(TagFilter.builder().filter(List.of("external->ids:len/before/2")).build(), PageRequest.of(0, 10, by(User_.TAG))).getContent())
			.extracting(u -> u.getTag())
			.containsExactly("+user/a");
	}

	@Test
	void testConfigValueFilterFailed() {
		userWithIds("+user/a", "1");

		assertThatThrownBy(() -> userService.page(TagFilter.builder().filter(List.of("external->ids:len/after/0")).build(), PageRequest.of(0, 10)))
			.isInstanceOf(AccessDeniedException.class);
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "MOD")
	void testInvalidConfigValueFilter() {
		assertThatThrownBy(() -> userService.page(TagFilter.builder().filter(List.of("config->ids:len/after/0")).build(), PageRequest.of(0, 10)))
			.isInstanceOf(InvalidQueryException.class);
	}

	@Test
	void testExternalSortIgnored() {
		userWithIds("+user/a", "2");
		userWithIds("+user/b", "1");

		assertThat(userService.page(TagFilter.builder().build(), PageRequest.of(0, 10, Sort.by("external->ids[0]"))).getContent())
			.hasSize(2);
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "MOD")
	void testExternalSort() {
		userWithIds("+user/a", "2");
		userWithIds("+user/b", "1");

		assertThat(userService.page(TagFilter.builder().build(), PageRequest.of(0, 10, Sort.by("external->ids[0]"))).getContent())
			.extracting(u -> u.getTag())
			.containsExactly("+user/b", "+user/a");
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "MOD")
	void testModDeleteAdminFailed() {
		var admin = new User();
		admin.setTag("+user/admin");
		admin.setRole("ROLE_ADMIN");
		userRepository.save(admin);

		assertThatThrownBy(() -> userService.delete("+user/admin"))
			.isInstanceOf(AccessDeniedException.class);
		assertThat(userRepository.existsByQualifiedTag("+user/admin"))
			.isTrue();
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "MOD")
	void testModDeleteSubOriginAdmin() {
		var admin = new User();
		admin.setTag("+user/admin");
		admin.setOrigin("@sub");
		admin.setRole("ROLE_ADMIN");
		userRepository.save(admin);

		userService.delete("+user/admin@sub");

		assertThat(userRepository.existsByQualifiedTag("+user/admin@sub"))
			.isFalse();
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "ADMIN")
	void testAdminDeleteAdmin() {
		var admin = new User();
		admin.setTag("+user/admin");
		admin.setRole("ROLE_ADMIN");
		userRepository.save(admin);

		userService.delete("+user/admin");

		assertThat(userRepository.existsByQualifiedTag("+user/admin"))
			.isFalse();
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "MOD")
	void testModDeleteMod() {
		var mod = new User();
		mod.setTag("+user/other");
		mod.setRole("ROLE_MOD");
		userRepository.save(mod);

		userService.delete("+user/other");

		assertThat(userRepository.existsByQualifiedTag("+user/other"))
			.isFalse();
	}
}
