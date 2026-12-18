package jasper.security;

import jasper.component.ConfigCache;
import jasper.config.Config.ServerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.UnknownHostException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HostCheckTest {
	@Mock ConfigCache configs;
	@InjectMocks HostCheck hostCheck;

	@Test
	void resolveRejectsPrivateAddresses() {
		when(configs.root()).thenReturn(ServerConfig.builder().build());

		assertThatThrownBy(() -> hostCheck.resolve("127.0.0.1")).isInstanceOf(UnknownHostException.class);
		assertThatThrownBy(() -> hostCheck.resolve("10.0.0.1")).isInstanceOf(UnknownHostException.class);
	}

	@Test
	void resolveReturnsCheckedAddresses() throws UnknownHostException {
		when(configs.root()).thenReturn(ServerConfig.builder().build());

		assertThat(hostCheck.resolve("93.184.215.14"))
			.extracting(a -> a.getHostAddress())
			.containsExactly("93.184.215.14");
	}

	@Test
	void resolveAllowsWhitelistedHosts() throws UnknownHostException {
		when(configs.root()).thenReturn(ServerConfig.builder().hostWhitelist(List.of("127.0.0.1")).build());

		assertThat(hostCheck.resolve("127.0.0.1")).isNotEmpty();
	}

	@Test
	void resolveRejectsBlacklistedHosts() {
		when(configs.root()).thenReturn(ServerConfig.builder()
			.hostWhitelist(List.of("127.0.0.1"))
			.hostBlacklist(List.of("127.0.0.1"))
			.build());

		assertThatThrownBy(() -> hostCheck.resolve("127.0.0.1")).isInstanceOf(UnknownHostException.class);
	}
}
