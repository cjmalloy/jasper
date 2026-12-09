package jasper.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import jasper.component.dto.ScimUserResource;
import jasper.config.Config.SecurityConfig;
import jasper.config.Props;
import jasper.security.Auth;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static jasper.security.AuthoritiesConstants.ADMIN;
import static jasper.security.AuthoritiesConstants.MOD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProfileManagerScimTest {

	ProfileManagerScim manager;
	ObjectMapper mapper = new ObjectMapper();

	@BeforeEach
	void setup() {
		manager = new ProfileManagerScim();
		manager.props = new Props();
		manager.auth = mock(Auth.class);
		var security = new SecurityConfig();
		security.setAuthoritiesClaim("roles");
		when(manager.auth.security()).thenReturn(security);
	}

	ScimUserResource scimUser(String userName, String roles) {
		var claims = mapper.createObjectNode();
		claims.put("roles", roles);
		return ScimUserResource.builder()
			.userName(userName)
			.active(true)
			.customClaims(claims)
			.build();
	}

	@Test
	void testMapUserSelectsHighestRole() {
		var dto = manager.mapUser(scimUser("admin", "ROLE_USER,ROLE_ADMIN"));

		assertThat(dto.getRole()).isEqualTo(ADMIN);
		assertThat(dto.getTag()).isEqualTo("+user/admin");
	}

	@Test
	void testMapUserTrimsRolesAndPrivateFlag() {
		var dto = manager.mapUser(scimUser("admin", " ROLE_USER , ROLE_ADMIN , ROLE_PRIVATE "));

		assertThat(dto.getRole()).isEqualTo(ADMIN);
		assertThat(dto.getTag()).isEqualTo("_user/admin");
	}

	@Test
	void testMapUserTrimsSingleRole() {
		var dto = manager.mapUser(scimUser("mod", " ROLE_MOD "));

		assertThat(dto.getRole()).isEqualTo(MOD);
		assertThat(dto.getTag()).isEqualTo("+user/mod");
	}
}
