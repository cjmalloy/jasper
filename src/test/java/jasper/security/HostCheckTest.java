package jasper.security;

import jasper.component.ConfigCache;
import jasper.config.Config.ServerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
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
	@InjectMocks HostCheck hostCheck;

	@Test
	void rejectsLocalhostRegardlessOfPort() {
		when(configs.root()).thenReturn(ServerConfig.builder().build());

		assertThat(hostCheck.validHost(URI.create("http://localhost:38022"))).isFalse();
		assertThat(hostCheck.validHost(URI.create("http://localhost:8080"))).isFalse();
		assertThat(hostCheck.validHost(URI.create("https://localhost:38022"))).isFalse();
		assertThat(hostCheck.validHost(URI.create("http://127.0.0.1:38022"))).isFalse();
	}

	@Test
	void wildcardRulesRespectDomainBoundariesAndBlacklistPrecedence() throws UnknownHostException {
		when(configs.root()).thenReturn(ServerConfig.builder()
			.hostWhitelist(List.of("*.example.com")).hostBlacklist(List.of("*.private.example.com")).build());
		var addresses = new InetAddress[]{InetAddress.getByName("93.184.215.14")};
		assertThat(ReflectionTestUtils.<Boolean>invokeMethod(hostCheck, "validHost", "provider.example.com", addresses)).isTrue();
		for (var host : List.of("example.com", "notexample.com", "a.PRIVATE.example.com.")) {
			assertThat(ReflectionTestUtils.<Boolean>invokeMethod(hostCheck, "validHost", host, addresses)).isFalse();
		}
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
