package jasper.service;

import jasper.IntegrationTest;
import jasper.component.ConfigCache;
import jasper.domain.Ext;
import jasper.domain.User;
import jasper.repository.ExtRepository;
import jasper.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.test.context.support.WithMockUser;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
public class OriginServiceIT {

	@Autowired
	OriginService originService;

	@Autowired
	UserRepository userRepository;

	@Autowired
	ExtRepository extRepository;

	@Autowired
	ConfigCache configCache;

	@BeforeEach
	void init() {
		userRepository.deleteAll();
		extRepository.deleteAll();
		configCache.clearUserCache();
	}

	@Test
	@WithMockUser(value = "+user/mod", roles = "MOD")
	void testModDeleteLocalOriginPreservesUsers() {
		var admin = new User();
		admin.setTag("+user/admin");
		admin.setRole("ROLE_ADMIN");
		userRepository.save(admin);

		var ext = new Ext();
		ext.setTag("test");
		extRepository.save(ext);

		originService.delete("", Instant.now().plusSeconds(60));

		assertThat(userRepository.existsByQualifiedTag("+user/admin")).isTrue();
		assertThat(extRepository.existsByQualifiedTag("test")).isFalse();
	}

	@Test
	@WithMockUser(value = "+user/mod", roles = "MOD")
	void testModDeleteSubOriginDeletesUsers() {
		var subAdmin = new User();
		subAdmin.setTag("+user/admin");
		subAdmin.setOrigin("@sub");
		subAdmin.setRole("ROLE_ADMIN");
		userRepository.save(subAdmin);

		originService.delete("@sub", Instant.now().plusSeconds(60));

		assertThat(userRepository.existsByQualifiedTag("+user/admin@sub")).isFalse();
	}

	@Test
	@WithMockUser(value = "+user/admin", roles = "ADMIN")
	void testAdminDeleteLocalOriginDeletesUsers() {
		var admin = new User();
		admin.setTag("+user/admin");
		admin.setRole("ROLE_ADMIN");
		userRepository.save(admin);

		originService.delete("", Instant.now().plusSeconds(60));

		assertThat(userRepository.existsByQualifiedTag("+user/admin")).isFalse();
	}
}
