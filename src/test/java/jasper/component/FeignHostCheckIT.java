package jasper.component;

import com.sun.net.httpserver.HttpServer;
import jasper.IntegrationTest;
import jasper.client.JasperClient;
import jasper.client.OembedClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@IntegrationTest
class FeignHostCheckIT {
	@Autowired
	JasperClient jasperClient;

	@Autowired
	OembedClient oembedClient;

	@Autowired
	TunnelClient tunnelClient;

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
		tunnelClient.tunnels.remove("test");
	}

	@Test
	void jasperClientChecksHost() {
		assertThatThrownBy(() -> jasperClient.refCursor(URI.create("http://127.0.0.1:" + port), ""));
		assertThatThrownBy(() -> jasperClient.refCursor(URI.create("http://localhost:" + port), ""));
		assertThat(hits).hasValue(0);
	}

	@Test
	void oembedClientChecksHost() {
		assertThatThrownBy(() -> oembedClient.oembed(URI.create("http://127.0.0.1:" + port + "/oembed"), Map.of("url", "https://example.com")));
		assertThat(hits).hasValue(0);
	}

	@Test
	void jasperClientAllowsLocalhostThroughTunnel() {
		tunnelClient.tunnels.put("test", new TunnelClient.TunnelInfo(port, 1, null));

		assertThat(jasperClient.refCursor(URI.create("http://localhost:" + port), "")).isNotNull();
		assertThat(hits).hasValue(1);
	}
}
