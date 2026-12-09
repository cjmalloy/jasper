package jasper.service;

import jasper.component.ProfileManager;
import jasper.errors.InvalidUserProfileException;
import jasper.repository.spec.QualifiedTag;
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
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static jasper.security.AuthoritiesConstants.ADMIN;
import static jasper.security.AuthoritiesConstants.MOD;
import static jasper.security.AuthoritiesConstants.USER;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringJUnitConfig(classes = { ProfileServiceTest.TestConfig.class, ProfileService.class })
@ActiveProfiles("scim")
@WithMockUser
class ProfileServiceTest {

	@Configuration
	@EnableMethodSecurity
	static class TestConfig {
		@Bean
		ProfileManager profileManager() {
			return mock(ProfileManager.class);
		}

		@Bean
		Auth auth() {
			return mock(Auth.class);
		}
	}

	@Autowired
	ProfileService service;

	@Autowired
	ProfileManager profileManager;

	@Autowired
	Auth auth;

	@BeforeEach
	void setup() {
		reset(profileManager, auth);
	}

	ProfileDto profile(String tag, String role) {
		var dto = new ProfileDto();
		dto.setTag(tag);
		dto.setRole(role);
		dto.setActive(true);
		return dto;
	}

	void stubMod() {
		when(auth.rootMod()).thenReturn(true);
		when(auth.hasRole("ADMIN")).thenReturn(false);
		when(auth.hasRole(ADMIN)).thenReturn(false);
		when(auth.hasRole("MOD")).thenReturn(true);
		when(auth.hasRole(MOD)).thenReturn(true);
		when(auth.hasRole(USER)).thenReturn(true);
		when(auth.hasRole("VIEWER")).thenReturn(true);
		when(auth.canReadTag(anyString())).thenReturn(true);
		when(auth.canWriteUserTag(anyString())).thenReturn(true);
		when(auth.freshLogin()).thenReturn(true);
		when(auth.getUserTag()).thenReturn(QualifiedTag.qt("+user/mod"));
	}

	void stubAdmin() {
		when(auth.rootMod()).thenReturn(true);
		when(auth.hasRole("ADMIN")).thenReturn(true);
		when(auth.hasRole(ADMIN)).thenReturn(true);
		when(auth.hasRole("MOD")).thenReturn(true);
		when(auth.hasRole(MOD)).thenReturn(true);
		when(auth.hasRole(USER)).thenReturn(true);
		when(auth.hasRole("VIEWER")).thenReturn(true);
		when(auth.canReadTag(anyString())).thenReturn(true);
		when(auth.canWriteUserTag(anyString())).thenReturn(true);
		when(auth.freshLogin()).thenReturn(true);
		when(auth.getUserTag()).thenReturn(QualifiedTag.qt("+user/root"));
	}

	@Test
	void testModCannotCreateAdmin() {
		stubMod();

		assertThatThrownBy(() -> service.create("+user/newadmin", "secret", ADMIN))
			.isInstanceOf(InvalidUserProfileException.class);
		verify(profileManager, never()).createUser(anyString(), anyString(), any());
	}

	@Test
	void testModCannotPromoteToAdmin() {
		stubMod();
		when(profileManager.getUser("alice")).thenReturn(profile("+user/alice", USER));

		assertThatThrownBy(() -> service.changeRole("+user/alice", ADMIN))
			.isInstanceOf(InvalidUserProfileException.class);
		verify(profileManager, never()).changeRoles(anyString(), any());
	}

	@Test
	void testModCannotModifyLocalAdminBlockedByPreAuthorize() {
		stubMod();
		when(auth.canWriteUserTag("+user/admin")).thenReturn(false);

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
	void testModCannotDemoteScimAdmin() {
		stubMod();
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> service.changeRole("+user/admin", USER))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).changeRoles(anyString(), any());
	}

	@Test
	void testModCannotChangeScimAdminPassword() {
		stubMod();
		when(auth.isUser("+user/admin")).thenReturn(false);
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> service.changePassword("+user/admin", "secret"))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).changePassword(anyString(), anyString());
	}

	@Test
	void testModCannotDeactivateScimAdmin() {
		stubMod();
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> service.setActive("+user/admin", false))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).setActive(anyString(), anyBoolean());
	}

	@Test
	void testModCannotDeleteScimAdmin() {
		stubMod();
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> service.delete("+user/admin"))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).deleteUser(anyString());
	}

	@Test
	void testModCanModifyNonAdminProfile() {
		stubMod();
		when(auth.isUser("+user/alice")).thenReturn(false);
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
	void testAdminCanModifyScimAdmin() {
		stubAdmin();
		when(auth.isUser("+user/admin")).thenReturn(false);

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
	void testUserCanChangeOwnPassword() {
		when(auth.isUser("+user/alice")).thenReturn(true);
		when(auth.freshLogin()).thenReturn(true);

		service.changePassword("+user/alice", "secret");

		verify(profileManager).changePassword("alice", "secret");
		verify(profileManager, never()).getUser(anyString());
	}
}
