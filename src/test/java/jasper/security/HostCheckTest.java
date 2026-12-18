package jasper.security;

import jasper.component.ConfigCache;
import jasper.component.TunnelClient;
import jasper.config.Config.ServerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HostCheckTest {
	@Mock ConfigCache configs;
	@Mock ObjectProvider<TunnelClient> tunnelClient;
	@Mock TunnelClient tunnels;
	@InjectMocks HostCheck hostCheck;

	@Test
	void allowsLocalhostOnlyOnOpenTunnelPorts() {
		when(configs.root()).thenReturn(ServerConfig.builder().build());
		when(tunnelClient.getIfAvailable()).thenReturn(tunnels);
		when(tunnels.isTunnelPort(38022)).thenReturn(true);

		assertThat(hostCheck.validHost(URI.create("http://localhost:38022"))).isTrue();
		assertThat(hostCheck.validHost(URI.create("http://localhost:8080"))).isFalse();
		assertThat(hostCheck.validHost(URI.create("https://localhost:38022"))).isFalse();
		assertThat(hostCheck.validHost(URI.create("http://127.0.0.1:38022"))).isFalse();
	}

	@Test
	void resolveRejectsPrivateAddresses() {
		when(configs.root()).thenReturn(ServerConfig.builder().build());

		assertThatThrownBy(() -> hostCheck.resolve("127.0.0.1")).isInstanceOf(UnknownHostException.class);
		assertThatThrownBy(() -> hostCheck.resolve("10.0.0.1")).isInstanceOf(UnknownHostException.class);
		assertThatThrownBy(() -> hostCheck.resolve("169.254.169.254")).isInstanceOf(UnknownHostException.class);
		assertThatThrownBy(() -> hostCheck.resolve("fe80::1")).isInstanceOf(UnknownHostException.class);
		assertThatThrownBy(() -> hostCheck.resolve("fc00::1")).isInstanceOf(UnknownHostException.class);
		assertThatThrownBy(() -> hostCheck.resolve("fd00::1")).isInstanceOf(UnknownHostException.class);
	}

	@Test
	void resolveReturnsCheckedPublicIpv6Address() throws UnknownHostException {
		when(configs.root()).thenReturn(ServerConfig.builder().build());

		assertThat(hostCheck.resolve("2606:4700:4700::1111"))
			.containsExactly(InetAddress.getByName("2606:4700:4700::1111"));
	}

	@Test
	void validHostRejectsMixedPublicAndPrivateAddresses() throws UnknownHostException {
		when(configs.root()).thenReturn(ServerConfig.builder().build());

		assertThat(ReflectionTestUtils.<Boolean>invokeMethod(hostCheck, "validHost", "mixed.example", new InetAddress[]{
			InetAddress.getByName("93.184.215.14"),
			InetAddress.getByName("10.0.0.1")
		})).isFalse();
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
