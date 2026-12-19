package jasper.config;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jasper.component.ConfigCache;
import jasper.management.SecurityMetersService;
import jasper.security.jwt.TokenProvider;
import jasper.security.jwt.TokenProviderImpl;
import jasper.security.jwt.TokenProviderImplNop;
import jasper.security.jwt.TokenProviderImplSaml;
import jasper.security.jwt.TokenProviderImplSwitch;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class AuthConfigProfileTest {

	ApplicationContextRunner runner(String... profiles) {
		return new ApplicationContextRunner()
			.withInitializer(ctx -> {
				ctx.getEnvironment().setActiveProfiles(profiles);
				ctx.getBeanFactory().registerSingleton("configCache", mock(ConfigCache.class));
			})
			.withBean(Props.class, Props::new)
			.withBean(SecurityMetersService.class, () -> new SecurityMetersService(new SimpleMeterRegistry()))
			.withUserConfiguration(AuthConfig.class);
	}

	void assertProvider(Class<? extends TokenProvider> type, String... profiles) {
		runner(profiles).run(ctx -> {
			assertThat(ctx).hasNotFailed();
			assertThat(ctx.getBean(TokenProvider.class)).isExactlyInstanceOf(type);
		});
	}

	@Test
	void testNoProfile() {
		assertProvider(TokenProviderImplNop.class);
	}

	@Test
	void testJwtProfile() {
		assertProvider(TokenProviderImpl.class, "jwt");
	}

	@Test
	void testSamlProfile() {
		assertProvider(TokenProviderImplSaml.class, "saml");
	}

	@Test
	void testJwtAndSamlProfiles() {
		assertProvider(TokenProviderImplSwitch.class, "jwt", "saml");
	}
}
