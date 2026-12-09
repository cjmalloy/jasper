package jasper.service;

import jasper.component.ProfileManager;
import jasper.repository.spec.QualifiedTag;
import jasper.security.Auth;
import jasper.service.dto.ProfileDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import static jasper.security.AuthoritiesConstants.ADMIN;
import static jasper.security.AuthoritiesConstants.MOD;
import static jasper.security.AuthoritiesConstants.USER;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProfileServiceTest {

	ProfileService service;
	ProfileManager profileManager;
	Auth auth;

	@BeforeEach
	void setup() {
		service = new ProfileService();
		profileManager = mock(ProfileManager.class);
		auth = mock(Auth.class);
		service.profileManager = profileManager;
		service.auth = auth;
	}

	ProfileDto profile(String tag, String role) {
		var dto = new ProfileDto();
		dto.setTag(tag);
		dto.setRole(role);
		dto.setActive(true);
		return dto;
	}

	@Test
	void testModCannotDemoteScimAdmin() {
		when(auth.hasRole(ADMIN)).thenReturn(false);
		when(auth.canWriteUserTag("+user/admin")).thenReturn(true);
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> service.changeRole("+user/admin", USER))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).changeRoles(anyString(), any());
	}

	@Test
	void testModCannotChangeScimAdminPassword() {
		when(auth.isUser("+user/admin")).thenReturn(false);
		when(auth.hasRole(ADMIN)).thenReturn(false);
		when(auth.canWriteUserTag("+user/admin")).thenReturn(true);
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> service.changePassword("+user/admin", "secret"))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).changePassword(anyString(), anyString());
	}

	@Test
	void testModCannotDeactivateScimAdmin() {
		when(auth.getUserTag()).thenReturn(QualifiedTag.qt("+user/mod"));
		when(auth.hasRole(ADMIN)).thenReturn(false);
		when(auth.canWriteUserTag("+user/admin")).thenReturn(true);
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> service.setActive("+user/admin", false))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).setActive(anyString(), anyBoolean());
	}

	@Test
	void testModCannotDeleteScimAdmin() {
		when(auth.hasRole(ADMIN)).thenReturn(false);
		when(auth.canWriteUserTag("+user/admin")).thenReturn(true);
		when(profileManager.getUser("admin")).thenReturn(profile("+user/admin", ADMIN));

		assertThatThrownBy(() -> service.delete("+user/admin"))
			.isInstanceOf(AccessDeniedException.class);
		verify(profileManager, never()).deleteUser(anyString());
	}

	@Test
	void testModCanModifyNonAdminProfile() {
		when(auth.getUserTag()).thenReturn(QualifiedTag.qt("+user/mod"));
		when(auth.isUser("+user/alice")).thenReturn(false);
		when(auth.hasRole(ADMIN)).thenReturn(false);
		when(auth.canWriteUserTag("+user/alice")).thenReturn(true);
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
		when(auth.getUserTag()).thenReturn(QualifiedTag.qt("+user/root"));
		when(auth.isUser("+user/admin")).thenReturn(false);
		when(auth.hasRole(ADMIN)).thenReturn(true);

		service.changeRole("+user/admin", MOD);
		service.changePassword("+user/admin", "secret");
		service.setActive("+user/admin", false);
		service.delete("+user/admin");

		verify(profileManager).changeRoles("admin", new String[]{ MOD });
		verify(profileManager).changePassword("admin", "secret");
		verify(profileManager).setActive("admin", false);
		verify(profileManager).deleteUser("admin");
	}

	@Test
	void testUserCanChangeOwnPassword() {
		when(auth.isUser("+user/alice")).thenReturn(true);

		service.changePassword("+user/alice", "secret");

		verify(profileManager).changePassword("alice", "secret");
		verify(profileManager, never()).getUser(anyString());
	}
}
