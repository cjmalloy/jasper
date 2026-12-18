package jasper.client;

import com.sun.net.httpserver.HttpServer;
import jasper.IntegrationTest;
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
class OembedClientIT {
	@Autowired
	OembedClient oembedClient;

	HttpServer server;
	String base;
	AtomicInteger hits = new AtomicInteger();

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		base = "http://127.0.0.1:" + server.getAddress().getPort();
		server.createContext("/oembed", exchange -> {
			try (exchange) {
				hits.incrementAndGet();
				var bytes = "{}".getBytes();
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
	void checksProviderHostWhenConnecting() {
		assertThatThrownBy(() -> oembedClient.oembed(URI.create(base + "/oembed"), Map.of("url", "https://example.com")));
		assertThat(hits).hasValue(0);
	}
}
