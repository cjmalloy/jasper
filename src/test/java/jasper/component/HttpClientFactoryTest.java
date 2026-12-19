package jasper.component;

import com.sun.net.httpserver.HttpServer;
import jasper.security.Auth;
import jasper.security.HostCheck;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.URI;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static jasper.security.HostCheck.Service.GENERAL;
import static jasper.security.HostCheck.Service.SCIM;
import static jasper.security.HostCheck.Service.JASPER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HttpClientFactoryTest {
	@Mock Auth auth;
	@Mock HostCheck hostCheck;
	@InjectMocks HttpClientFactory factory;

	HttpServer server;
	String base;
	AtomicInteger busyHits = new AtomicInteger();
	AtomicInteger targetHits = new AtomicInteger();

	@BeforeEach
	void start() throws IOException {
		when(auth.getOrigin()).thenReturn("");
		lenient().when(hostCheck.validHost(eq(GENERAL), any(URI.class))).thenReturn(true);
		lenient().when(hostCheck.resolve(eq(GENERAL), anyString())).thenAnswer(i -> InetAddress.getAllByName(i.getArgument(1)));
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		base = "http://127.0.0.1:" + server.getAddress().getPort();
		for (var code : new int[]{ 301, 302, 303, 307, 308 }) {
			server.createContext("/redirect/" + code, exchange -> {
				try (exchange) {
					exchange.getRequestBody().readAllBytes();
					exchange.getResponseHeaders().set("Location", "/target");
					exchange.sendResponseHeaders(code, -1);
				}
			});
		}
		server.createContext("/redirect/cross", exchange -> {
			try (exchange) {
				exchange.getResponseHeaders().set("Location", "http://localhost:" + server.getAddress().getPort() + "/target");
				exchange.sendResponseHeaders(302, -1);
			}
		});
		server.createContext("/target", exchange -> {
			try (exchange) {
				targetHits.incrementAndGet();
				exchange.sendResponseHeaders(200, -1);
			}
		});
		server.createContext("/busy", exchange -> {
			try (exchange) {
				exchange.getRequestBody().readAllBytes();
				busyHits.incrementAndGet();
				exchange.getResponseHeaders().set("Retry-After", "1");
				exchange.sendResponseHeaders(exchange.getRequestURI().getQuery().equals("429") ? 429 : 503, -1);
			}
		});
		server.start();
	}

	@AfterEach
	void stop() {
		server.stop(0);
		factory.cleanup();
	}

	int execute(CloseableHttpClient client, HttpUriRequestBase request) throws IOException {
		return client.execute(request, response -> response.getCode());
	}

	HttpPost post(String path) {
		var post = new HttpPost(base + path);
		post.setEntity(new StringEntity("[]"));
		return post;
	}

	@ParameterizedTest
	@ValueSource(ints = { 301, 302, 307, 308 })
	void serialClientDoesNotFollowPostRedirects(int code) throws IOException {
		assertThat(execute(factory.getSerialClient(GENERAL), post("/redirect/" + code))).isEqualTo(code);
		assertThat(targetHits).hasValue(0);
	}

	@Test
	void rechecksConnectedPeerWhenTheHostPolicyChanges() throws IOException {
		var client = factory.getClient();
		var url = "http://example.invalid:" + server.getAddress().getPort() + "/target";
		var peer = InetAddress.getByName("127.0.0.1");
		doReturn(new InetAddress[]{peer}).doReturn(new InetAddress[]{InetAddress.getByName("93.184.215.14")})
			.when(hostCheck).resolve(GENERAL, "example.invalid");
		assertThat(execute(client, new HttpGet(url))).isEqualTo(200);
		doThrow(new HostCheck.InvalidHostException("example.invalid")).when(hostCheck).checkAddresses(GENERAL, "example.invalid", peer);
		assertThatThrownBy(() -> execute(client, new HttpGet(url))).isInstanceOf(HostCheck.InvalidHostException.class);
		assertThat(targetHits).hasValue(1);
	}

	@Test
	void checksSockJsHandshakeIndependentlyOfInfoRequest() throws Exception {
		var url = URI.create("http://example.invalid:" + server.getAddress().getPort() + "/stomp");
		server.createContext("/stomp/", exchange -> {
			try (exchange) {
				targetHits.incrementAndGet();
				var bytes = "{\"websocket\":true}".getBytes();
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		doReturn(new InetAddress[]{InetAddress.getByName("127.0.0.1")})
			.doThrow(new HostCheck.InvalidHostException("example.invalid")).when(hostCheck).resolve(JASPER, "example.invalid");
		var socks = factory.getSockJsClient(new TunnelClient.Reservation(url, false, () -> {}));
		assertThatThrownBy(() -> socks.execute(new TextWebSocketHandler(), url.toString()).get(10, TimeUnit.SECONDS))
			.hasRootCauseInstanceOf(HostCheck.InvalidHostException.class);
		assertThat(targetHits).hasValue(1);
	}

	@Test
	void localClientFallsBackToIpv6Loopback() throws IOException {
		var loopback = InetAddress.getByName("::1");
		assumeTrue(NetworkInterface.getByInetAddress(loopback) != null);
		var ipv6 = HttpServer.create(new InetSocketAddress(loopback, 0), 0);
		ipv6.createContext("/", exchange -> {
			try (exchange) {
				exchange.sendResponseHeaders(204, -1);
			}
		});
		ipv6.start();
		try {
			var request = new HttpGet("http://localhost:" + ipv6.getAddress().getPort());
			assertThat(execute(factory.getLocalClient(), request)).isEqualTo(204);
		} finally {
			ipv6.stop(0);
		}
	}

	@Test
	void localClientDoesNotForwardScopedRequests() throws IOException {
		var local = "http://localhost:" + server.getAddress().getPort();
		assertThat(execute(factory.getLocalClient(), new HttpGet(local + "/redirect/302"))).isEqualTo(302);
		assertThat(targetHits).hasValue(0);
	}

	@Test
	void scimClientFollowsOnlySameOriginReadRedirects() throws IOException {
		when(hostCheck.validHost(eq(SCIM), any(URI.class))).thenReturn(true);
		when(hostCheck.resolve(eq(SCIM), anyString())).thenAnswer(i -> InetAddress.getAllByName(i.getArgument(1)));
		var scim = factory.getSerialClient(SCIM);
		assertThat(execute(scim, new HttpGet(base + "/redirect/302"))).isEqualTo(200);
		assertThat(execute(scim, post("/redirect/303"))).isEqualTo(303);
		assertThatThrownBy(() -> execute(scim, new HttpGet(base + "/redirect/cross")))
			.hasRootCauseMessage("Cross-origin SCIM redirect.");
		assertThat(targetHits).hasValue(1);
	}

	@Test
	void serialClientFollowsSeeOtherAndGetRedirects() throws IOException {
		assertThat(execute(factory.getSerialClient(GENERAL), post("/redirect/303"))).isEqualTo(200);
		assertThat(execute(factory.getSerialClient(GENERAL), new HttpGet(base + "/redirect/302"))).isEqualTo(200);
		assertThat(targetHits).hasValue(2);
	}

	@ParameterizedTest
	@ValueSource(strings = { "429", "503" })
	@Timeout(5)
	void serialClientDoesNotRetryPostOnStatus(String code) throws IOException {
		assertThat(execute(factory.getSerialClient(GENERAL), post("/busy?" + code))).isEqualTo(Integer.parseInt(code));
		assertThat(busyHits).hasValue(1);
	}

	@ParameterizedTest
	@ValueSource(strings = { "429", "503" })
	@Timeout(5)
	void pooledClientDoesNotRetryOnStatus(String code) throws IOException {
		assertThat(execute(factory.getClient(), new HttpGet(base + "/busy?" + code))).isEqualTo(Integer.parseInt(code));
		assertThat(busyHits).hasValue(1);
	}
}
