package jasper.service;

import jasper.component.ConfigCache;
import jasper.component.ProfileManager;
import jasper.config.Config.SecurityConfig;
import jasper.config.Config.ServerConfig;
import jasper.config.Props;
import jasper.config.SecurityConfiguration;
import jasper.domain.User;
import jasper.errors.InvalidUserProfileException;
import jasper.security.Auth;
import jasper.service.dto.ProfileDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.util.Optional;

import static jasper.security.AuthoritiesConstants.ADMIN;
import static jasper.security.AuthoritiesConstants.MOD;
import static jasper.security.AuthoritiesConstants.USER;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringJUnitConfig(classes = { ProfileServiceTest.TestConfig.class, ProfileService.class })
@ActiveProfiles("scim")
class ProfileServiceTest {

	static class TestAuth extends Auth {
		TestAuth(ConfigCache configs, Optional<ProfileManager> profileManager) {
			super(new Props(), new SecurityConfiguration().roleHierarchy(), configs, null, profileManager);
		}

		@Override
		public boolean freshLogin() {
			return true;
		}

		void clearCache() {
			authentication = null;
			roles = null;
			claims = null;
			principal = null;
			userTag = null;
			origin = null;
			user = null;
			readAccess = null;
			writeAccess = null;
			tagReadAccess = null;
			tagWriteAccess = null;
		}
	}

	@Configuration
	@EnableMethodSecurity
	static class TestConfig {
		@Bean
		TestAuth auth(ConfigCache configCache, ProfileManager profileManager) {
			return new TestAuth(configCache, Optional.of(profileManager));
		}
	}

	@Autowired
	ProfileService service;

	@MockitoBean
	ProfileManager profileManager;

	@MockitoBean
	ConfigCache configCache;

	@Autowired
	TestAuth auth;

	@BeforeEach
	void setup() {
		reset(profileManager, configCache);
		auth.clearCache();
		when(configCache.root()).thenReturn(new ServerConfig());
		when(configCache.security(anyString())).thenReturn(new SecurityConfig());
	}

	ProfileDto profile(String tag, String role) {
		var dto = new ProfileDto();
		dto.setTag(tag);
		dto.setRole(role);
		dto.setActive(true);
		return dto;
	}

	@Test
	@WithMockUser(username = "+user/mod", roles = "MOD")
	void testModCannotCreateAdmin() {
		assertThatThrownBy(() -> service.create("+user/newadmin", "secret", ADMIN))
			.isInstanceOf(InvalidUserProfileException.class);
		verify(profileManager, never()).createUser(anyString(), anyString(), any());
	}

	@Test
	@WithMockUser(username = "+user/mod", roles = "MOD")
	void testModCannotPromoteToAdmin() {
		when(profileManager.getUser("alice")).thenReturn(profile("+user/alice", USER));

		assertThatThrownBy(() -> service.changeRole("+user/alice", ADMIN))
			.isInstanceOf(InvalidUserProfileException.class);
		verify(profileManager, never()).changeRoles(anyString(), any());
	}

	@Test
	@WithMockUser(username = "+user/mod", roles = "MOD")
	void testModCannotModifyLocalAdminWithoutScimLookup() {
		var localAdmin = new User();
		localAdmin.setTag("+user/admin");
		localAdmin.setRole(ADMIN);
		when(configCache.getUser("+user/admin")).thenReturn(localAdmin);

		assertThatThrownBy(() -> service.changePassword("+user/admin", "secret"))
			.isInstanceOf(AccessDeniedException.class);
		assertThatThrownBy(() -> service.changeRole("+user/admin", USER))
			.isInstanceOf(AccessDeniedException.class);
		assertThatThrownBy(() -> service.setActive("+user/admin", false))
			.isInstanceOf(AccessDeniedException.class);
		assertThatThrownBy(() -> service.delete("+user/admin"))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).getUser(anyString());
	}

	@Test
	@WithMockUser(username = "+user/mod", roles = "MOD")
	void testModCannotDemoteScimAdmin() {
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> service.changeRole("+user/admin", USER))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).changeRoles(anyString(), any());
	}

	@Test
	@WithMockUser(username = "+user/mod", roles = "MOD")
	void testModCannotChangeScimAdminPassword() {
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> service.changePassword("+user/admin", "secret"))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).changePassword(anyString(), anyString());
	}

	@Test
	@WithMockUser(username = "+user", roles = "MOD")
	void testRootTagModCannotChangeScimAdminPassword() {
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> service.changePassword("+user/admin", "secret"))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).changePassword(anyString(), anyString());
	}

	@Test
	@WithMockUser(username = "+user/mod", roles = "MOD")
	void testModCannotDeactivateScimAdmin() {
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> service.setActive("+user/admin", false))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).setActive(anyString(), anyBoolean());
	}

	@Test
	@WithMockUser(username = "+user/mod", roles = "MOD")
	void testModCannotDeleteScimAdmin() {
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> service.delete("+user/admin"))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).deleteUser(anyString());
	}

	@Test
	@WithMockUser(username = "+user/mod", roles = "MOD")
	void testModCanModifyNonAdminProfile() {
		when(profileManager.getUser("alice")).thenReturn(profile("+user/alice", USER));

		service.changeRole("+user/alice", MOD);
		service.changePassword("+user/alice", "secret");
		service.setActive("+user/alice", false);
		service.delete("+user/alice");

		verify(profileManager).changeRoles("alice", new String[]{ MOD });
		verify(profileManager).changePassword("alice", "secret");
		verify(profileManager).setActive("alice", false);
		verify(profileManager).deleteUser("alice");
	}

	@Test
	@WithMockUser(username = "+user/root", roles = "ADMIN")
	void testAdminCanModifyScimAdmin() {
		service.changeRole("+user/admin", MOD);
		service.changePassword("+user/admin", "secret");
		service.setActive("+user/admin", false);
		service.delete("+user/admin");

		verify(profileManager).changeRoles("admin", new String[]{ MOD });
		verify(profileManager).changePassword("admin", "secret");
		verify(profileManager).setActive("admin", false);
		verify(profileManager).deleteUser("admin");
		verify(profileManager, never()).getUser(anyString());
	}

	@Test
	@WithMockUser(username = "+user/alice", roles = "USER")
	void testUserCanChangeOwnPassword() {
		var security = new SecurityConfig();
		security.setMinWriteRole(MOD);
		when(configCache.security(anyString())).thenReturn(security);
		when(profileManager.getUser("alice")).thenReturn(profile("+user/alice", USER));

		service.changePassword("+user/alice", "secret");

		verify(profileManager).changePassword("alice", "secret");
	}

	@Test
	@WithMockUser(username = "+user/admin", roles = "MOD")
	void testModWithAdoptedUserTagCannotModifyScimAdmin() {
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> service.changePassword("+user/admin", "secret"))
			.isInstanceOf(AccessDeniedException.class);
		assertThatThrownBy(() -> service.changeRole("+user/admin", USER))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).changePassword(anyString(), anyString());
		verify(profileManager, never()).changeRoles(anyString(), any());
	}

	@Test
	@WithMockUser(username = "+user/mod", roles = "MOD")
	void testRootUserTagIsNotSlicedIntoUsername() {
		assertThatThrownBy(() -> service.changeRole("+user", USER))
			.isInstanceOf(InvalidUserProfileException.class);
		verify(profileManager, never()).changeRoles(anyString(), any());
	}
}
