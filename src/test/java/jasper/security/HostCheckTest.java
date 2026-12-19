package jasper.security;

import jasper.component.ConfigCache;
import jasper.config.Config.ServerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;

import static jasper.security.HostCheck.Service.GENERAL;
import static jasper.security.HostCheck.Service.JASPER;
import static jasper.security.HostCheck.Service.SCIM;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HostCheckTest {
	@Mock ConfigCache configs;
	@InjectMocks HostCheck hostCheck;

	@Test
	void serviceWhitelistsAreIndependentAndShareTheBlacklist() {
		var local = URI.create("http://127.0.0.1");
		var publicHost = URI.create("https://93.184.215.14");
		var hosts = List.of("127.0.0.1");
		when(configs.root()).thenReturn(ServerConfig.builder().hostWhitelist(hosts).build());
		for (var service : List.of(JASPER, SCIM)) {
			assertThat(hostCheck.validHost(service, local)).isFalse();
			assertThat(hostCheck.validHost(service, publicHost)).isTrue();
		}
		when(configs.root()).thenReturn(ServerConfig.builder().scimWhitelist(hosts).build());
		assertThat(hostCheck.validHost(SCIM, local)).isTrue();
		assertThat(hostCheck.validHost(SCIM, publicHost)).isFalse();
		assertThat(hostCheck.validHost(JASPER, local)).isFalse();
		assertThat(hostCheck.validHost(GENERAL, local)).isFalse();
		when(configs.root()).thenReturn(ServerConfig.builder().hostWhitelist(hosts).jasperWhitelist(hosts)
			.scimWhitelist(hosts).hostBlacklist(hosts).build());
		for (var service : HostCheck.Service.values()) {
			assertThat(hostCheck.validHost(service, local)).isFalse();
		}
	}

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
		hostCheck.checkAddresses(GENERAL, "provider.example.com", addresses);
		for (var host : List.of("example.com", "notexample.com", "a.PRIVATE.example.com.")) {
			assertThatThrownBy(() -> hostCheck.checkAddresses(GENERAL, host, addresses)).isInstanceOf(HostCheck.InvalidHostException.class);
		}
	}

	@Test
	void sharedIpv4SpaceRequiresExplicitWhitelist() throws UnknownHostException {
		when(configs.root()).thenReturn(ServerConfig.builder().build());
		for (var host : List.of("100.64.0.0", "100.100.100.200", "100.127.255.255")) {
			assertThatThrownBy(() -> hostCheck.resolve(host)).isInstanceOf(HostCheck.InvalidHostException.class);
		}
		assertThat(hostCheck.resolve("100.63.255.255")).isNotEmpty();
		assertThat(hostCheck.resolve("100.128.0.0")).isNotEmpty();
		when(configs.root()).thenReturn(ServerConfig.builder().hostWhitelist(List.of("100.64.0.1")).build());
		assertThat(hostCheck.resolve("100.64.0.1")).isNotEmpty();
	}

	@Test
	void ipv6RulesCompareAddressesRegardlessOfBracketsOrCompression() throws UnknownHostException {
		var uri = URI.create("https://[2606:4700:4700::1111]/");
		when(configs.root()).thenReturn(ServerConfig.builder().hostWhitelist(List.of("2606:4700:4700:0:0:0:0:1111")).build());
		assertThat(hostCheck.validHost(uri)).isTrue();
		when(configs.root()).thenReturn(ServerConfig.builder().hostBlacklist(List.of("[2606:4700:4700::1111]")).build());
		assertThatThrownBy(() -> hostCheck.resolve("2606:4700:4700:0:0:0:0:1111")).isInstanceOf(HostCheck.InvalidHostException.class);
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

		assertThatThrownBy(() -> hostCheck.checkAddresses(GENERAL, "mixed.example",
			InetAddress.getByName("93.184.215.14"),
			InetAddress.getByName("10.0.0.1")
		)).isInstanceOf(HostCheck.InvalidHostException.class);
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

	@Test
	void ipv4BlacklistMatchesAlternateLiteralForms() {
		when(configs.root()).thenReturn(ServerConfig.builder().hostBlacklist(List.of("93.184.215.14")).build());
		for (var host : List.of("93.184.215.14", "93.184.215.014", "1572394766", "93.12113678")) {
			assertThat(hostCheck.validHost(URI.create("https://" + host))).isFalse();
		}
	}

	@Test
	void ipBlacklistAppliesToResolvedAddresses() throws UnknownHostException {
		when(configs.root()).thenReturn(ServerConfig.builder().hostBlacklist(List.of("93.184.215.14")).build());
		var addresses = new InetAddress[]{InetAddress.getByName("93.184.215.14")};
		for (var service : HostCheck.Service.values()) {
			assertThatThrownBy(() -> hostCheck.checkAddresses(service, "alias.example", addresses))
				.isInstanceOf(HostCheck.InvalidHostException.class);
		}
	}

	@Test
	void ipv6BlacklistIgnoresScopeId() {
		when(configs.root()).thenReturn(ServerConfig.builder().hostBlacklist(List.of("2606:4700:4700::1111")).build());
		assertThat(hostCheck.validHost(URI.create("https://[2606:4700:4700::1111%1]/"))).isFalse();
		assertThat(hostCheck.validHost(URI.create("https://[2606:4700:4700::1111]/"))).isFalse();
	}
}
