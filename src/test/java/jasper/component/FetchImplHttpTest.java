package jasper.component;

import com.sun.net.httpserver.HttpServer;
import jasper.security.Auth;
import jasper.security.HostCheck;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;

import static jasper.security.HostCheck.Service.GENERAL;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FetchImplHttpTest {
	@Mock Auth auth;
	@Mock HostCheck hostCheck;
	@Mock ConfigCache configs;
	@Mock TorrentFetch torrentFetch;
	@InjectMocks HttpClientFactory factory;
	@InjectMocks FetchImplHttp fetch;

	HttpServer server;
	String base;

	@BeforeEach
	void start() throws IOException {
		lenient().when(auth.getOrigin()).thenReturn("");
		lenient().when(hostCheck.validHost(any(URI.class))).thenReturn(true);
		lenient().when(hostCheck.validHost(eq(GENERAL), any(URI.class))).thenReturn(true);
		lenient().when(hostCheck.resolve(eq(GENERAL), anyString())).thenAnswer(i -> InetAddress.getAllByName(i.getArgument(1)));
		fetch.httpClientFactory = factory;
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		base = "http://127.0.0.1:" + server.getAddress().getPort();
		server.createContext("/redirect", exchange -> {
			try (exchange) {
				exchange.getResponseHeaders().set("Location", "/file");
				exchange.getResponseHeaders().set("Set-Cookie", "session=local; Path=/");
				exchange.sendResponseHeaders(301, -1);
			}
		});
		server.createContext("/file", exchange -> {
			try (exchange) {
				var bytes = (exchange.getRequestHeaders().containsKey("Cookie") ? "cookie sent" : "payload").getBytes(UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "text/plain");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		server.createContext("/torrent", exchange -> {
			try (exchange) {
				var bytes = new byte[] {1, 2, 3};
				exchange.getResponseHeaders().set("Content-Type", "application/x-bittorrent; charset=binary");
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		server.createContext("/downloads/file.torrent", exchange -> {
			try (exchange) {
				var bytes = new byte[] {1, 2, 3};
				exchange.sendResponseHeaders(200, bytes.length);
				exchange.getResponseBody().write(bytes);
			}
		});
		server.createContext("/redirect-torrent", exchange -> {
			try (exchange) {
				exchange.getResponseHeaders().set("Location", "/downloads/file.torrent");
				exchange.sendResponseHeaders(301, -1);
			}
		});
		server.start();
	}

	@AfterEach
	void stop() {
		server.stop(0);
		factory.cleanup();
	}

	@Test
	void checksRedirectTargetBeforeFetching() {
		when(hostCheck.validHost(GENERAL, URI.create(base + "/file"))).thenReturn(false);

		assertThatThrownBy(() -> fetch.doScrape(base + "/redirect", ""))
			.isInstanceOf(IOException.class)
			.hasMessageContaining("Invalid redirect host");
	}

	@Test
	void checksResolvedAddressWhenConnecting() throws IOException {
		// The host passed the URL check, but DNS now points somewhere invalid.
		when(hostCheck.resolve(eq(GENERAL), anyString())).thenThrow(new UnknownHostException("Invalid host: 127.0.0.1"));

		assertThatThrownBy(() -> fetch.doScrape(base + "/file", ""))
			.isInstanceOf(UnknownHostException.class)
			.hasMessageContaining("Invalid host");
	}

	@Test
	@Timeout(10)
	void redirectsStreamWithoutCookiesAndReleasePoolSlots() throws IOException {
		// Exceed the four connections per route, including partially read responses.
		for (var i = 0; i < 6; i++) {
			try (var response = fetch.doScrape(base + "/redirect", "");
				var stream = response.getInputStream()) {
				assertThat(response.getMimeType()).isEqualTo("text/plain");
				if (i < 5) assertThat(stream.read()).isEqualTo((int) 'p');
				else assertThat(new String(stream.readAllBytes(), UTF_8)).isEqualTo("payload");
			}
		}
	}

	@Test
	void fetchesMagnetWithTorrentClient() throws IOException {
		var request = mock(Fetch.FileRequest.class);
		var magnet = "magnet:?xt=urn:btih:0123456789012345678901234567890123456789";
		when(torrentFetch.fetch(magnet)).thenReturn(request);

		assertThat(fetch.doScrape(magnet, "")).isSameAs(request);
	}

	@Test
	void downloadsHttpTorrentPayload() throws IOException {
		var request = mock(Fetch.FileRequest.class);
		when(torrentFetch.fetch(any(InputStream.class))).thenAnswer(i -> {
			assertThat(i.<InputStream>getArgument(0).readAllBytes()).containsExactly(1, 2, 3);
			return request;
		});

		assertThat(fetch.doScrape(base + "/torrent", "")).isSameAs(request);
	}

	@Test
	void detectsTorrentPathAfterRedirect() throws IOException {
		var request = mock(Fetch.FileRequest.class);
		when(torrentFetch.fetch(any(InputStream.class))).thenAnswer(i -> {
			assertThat(i.<InputStream>getArgument(0).readAllBytes()).containsExactly(1, 2, 3);
			return request;
		});

		assertThat(fetch.doScrape(base + "/redirect-torrent", "")).isSameAs(request);
	}

	@Test
	void returnsNonTorrentHttpResponseNormally() throws IOException {
		try (var response = fetch.doScrape(base + "/file", "");
			var stream = response.getInputStream()) {
			assertThat(new String(stream.readAllBytes(), UTF_8)).isEqualTo("payload");
		}
		verifyNoInteractions(torrentFetch);
	}
}
