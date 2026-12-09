package jasper.service;

import jasper.IntegrationTest;
import jasper.component.ConfigCache;
import jasper.component.ProfileManager;
import jasper.domain.User;
import jasper.errors.NotFoundException;
import jasper.repository.UserRepository;
import jasper.service.dto.ProfileDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static jasper.security.AuthoritiesConstants.ADMIN;
import static jasper.security.AuthoritiesConstants.BANNED;
import static jasper.security.AuthoritiesConstants.USER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@IntegrationTest
@TestPropertySource(properties = "spring.profiles.include=scim")
public class UserServiceScimIT {

	@Autowired
	UserService userService;

	@Autowired
	ProfileService profileService;

	@Autowired
	UserRepository userRepository;

	@Autowired
	ConfigCache configCache;

	@MockitoBean
	ProfileManager profileManager;

	@BeforeEach
	void init() {
		reset(profileManager);
		userRepository.deleteAll();
		configCache.clearUserCache();
	}

	User saveUserWithoutRole(String tag) {
		var user = new User();
		user.setTag(tag);
		user.setName("Initial");
		return userRepository.save(user);
	}

	ProfileDto profile(String tag, String role) {
		var dto = new ProfileDto();
		dto.setTag(tag);
		dto.setRole(role);
		dto.setActive(true);
		return dto;
	}

	@Test
	@WithMockUser(value = "+user/mod", roles = "MOD")
	void testModCannotDeleteBanUpdateOrKeygenScimAdmin() {
		var admin = saveUserWithoutRole("+user/admin");
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> userService.delete("+user/admin"))
			.isInstanceOf(AccessDeniedException.class);
		assertThatThrownBy(() -> profileService.delete("+user/admin"))
			.isInstanceOf(AccessDeniedException.class);

		admin.setRole(BANNED);
		assertThatThrownBy(() -> userService.update(admin))
			.isInstanceOf(AccessDeniedException.class);

		admin.setRole(null);
		admin.setName("Overwritten");
		assertThatThrownBy(() -> userService.update(admin))
			.isInstanceOf(AccessDeniedException.class);

		assertThatThrownBy(() -> userService.keygen("+user/admin"))
			.isInstanceOf(AccessDeniedException.class);

		var tombstone = new User();
		tombstone.setTag("+user/admin/deleted");
		assertThatThrownBy(() -> userService.push(tombstone))
			.isInstanceOf(AccessDeniedException.class);

		var fetched = userRepository.findOneByQualifiedTag("+user/admin").orElseThrow();
		assertThat(fetched.getRole()).isEmpty();
		assertThat(fetched.getName()).isEqualTo("Initial");
		verify(profileManager, never()).deleteUser(anyString());
	}

	@Test
	@WithMockUser(value = "+user/mod", roles = "MOD")
	void testModCanModifyNonAdminScimUser() throws Exception {
		var alice = saveUserWithoutRole("+user/alice");
		when(profileManager.getUser("alice")).thenReturn(profile("+user/alice", USER));

		alice.setRole(BANNED);
		userService.update(alice);
		assertThat(userRepository.findOneByQualifiedTag("+user/alice").orElseThrow().getRole())
			.isEqualTo(BANNED);

		userService.keygen("+user/alice");
		userService.delete("+user/alice");
		assertThat(userRepository.existsByQualifiedTag("+user/alice")).isFalse();
	}

	@Test
	@WithMockUser(value = "+user/mod", roles = "MOD")
	void testModCanModifyLocalOnlyUserNotInScim() {
		var local = saveUserWithoutRole("+user/localonly");
		when(profileManager.getUser("localonly")).thenThrow(new NotFoundException("User localonly"));

		local.setName("Updated");
		userService.update(local);
		assertThat(userRepository.findOneByQualifiedTag("+user/localonly").orElseThrow().getName())
			.isEqualTo("Updated");

		userService.delete("+user/localonly");
		assertThat(userRepository.existsByQualifiedTag("+user/localonly")).isFalse();
	}

	@Test
	@WithMockUser(value = "+user/root", roles = "ADMIN")
	void testAdminCanModifyScimAdminWithoutScimLookup() throws Exception {
		var admin = saveUserWithoutRole("+user/admin");

		admin.setName("Updated");
		userService.update(admin);
		assertThat(userRepository.findOneByQualifiedTag("+user/admin").orElseThrow().getName())
			.isEqualTo("Updated");

		userService.keygen("+user/admin");
		userService.delete("+user/admin");
		assertThat(userRepository.existsByQualifiedTag("+user/admin")).isFalse();
		verify(profileManager, never()).getUser(anyString());
	}
}
