package jasper.component;

import com.sun.net.httpserver.HttpServer;
import jasper.IntegrationTest;
import jasper.client.JasperClient;
import jasper.client.OembedClient;
import jasper.config.Props;
import jasper.security.HostCheck;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static jasper.config.FeignConfiguration.withLocalJasperPort;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@IntegrationTest
class FeignHostCheckIT {
	@Autowired
	JasperClient jasperClient;

	@Autowired
	OembedClient oembedClient;

	@Autowired
	Props props;

	HttpServer server;
	int port;
	AtomicInteger hits = new AtomicInteger();

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		port = server.getAddress().getPort();
		server.createContext("/", exchange -> {
			try (exchange) {
				hits.incrementAndGet();
				var bytes = "\"2020-01-01T00:00:00Z\"".getBytes();
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		server.start();
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	@Test
	void jasperClientChecksHost() {
		assertThatThrownBy(() -> jasperClient.refCursor(URI.create("http://127.0.0.1:" + port), ""));
		assertThatThrownBy(() -> jasperClient.refCursor(URI.create("http://localhost:" + port), ""));
		assertThat(hits).hasValue(0);
	}

	@Test
	void oembedClientChecksHost() {
		assertThatThrownBy(() -> oembedClient.oembed(URI.create("http://127.0.0.1:" + port + "/oembed"), Map.of("url", "https://example.com")))
			.hasRootCauseInstanceOf(UnknownHostException.class).hasRootCauseMessage("Invalid host: 127.0.0.1");
		assertThat(hits).hasValue(0);
	}

	@Test
	void dnsFailureIsNotReportedAsPolicyRejection() {
		assertThatThrownBy(() -> oembedClient.oembed(URI.create("https://missing.invalid/oembed"), Map.of("url", "https://example.com")))
			.hasRootCauseInstanceOf(UnknownHostException.class)
			.rootCause().isNotInstanceOf(HostCheck.InvalidHostException.class);
	}

	@Test
	void rechecksPolicyOnReusedConnections() {
		var overrides = props.getOverride().getServer();
		var previous = overrides.getJasperWhitelist();
		var local = URI.create("http://localhost:" + port);
		try {
			overrides.setJasperWhitelist(List.of("localhost"));
			assertThat(jasperClient.refCursor(local, "")).isNotNull();
			assertThatThrownBy(() -> oembedClient.oembed(local, Map.of("url", "https://example.com")))
				.hasRootCauseMessage("Invalid host: localhost");
			overrides.setJasperWhitelist(List.of("example.com"));
			assertThatThrownBy(() -> jasperClient.refCursor(local, "")).hasRootCauseMessage("Invalid host: localhost");
			assertThat(hits).hasValue(1);
		} finally {
			overrides.setJasperWhitelist(previous);
		}
	}

	@Test
	void onlyScopedJasperRequestsCanUseTheLocalPort() {
		var local = URI.create("http://localhost:" + port);
		withLocalJasperPort(port, () -> {
			assertThatThrownBy(() -> withLocalJasperPort(-1, () -> jasperClient.refCursor(local, "")))
				.hasRootCauseMessage("Invalid host: localhost");
			assertThat(jasperClient.refCursor(local, "")).isNotNull();
			assertThatThrownBy(() -> oembedClient.oembed(local, Map.of("url", "https://example.com")))
				.hasRootCauseMessage("Invalid host: localhost");
		});
		assertThatThrownBy(() -> jasperClient.refCursor(local, "")).hasRootCauseMessage("Invalid host: localhost");
		assertThat(hits).hasValue(1);
	}
}
