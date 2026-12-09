package jasper.security.jwt;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.KeySourceException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static jasper.security.jwt.JwksRemoteIT.akp;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(OutputCaptureExtension.class)
class MlDsaJwksTest {
	static final Duration READ_TIMEOUT = Duration.ofSeconds(1);

	HttpServer server;
	ExecutorService handlers;
	volatile String body;
	volatile Duration delay = Duration.ZERO;
	final AtomicInteger requests = new AtomicInteger();
	final CountDownLatch release = new CountDownLatch(1);
	volatile CountDownLatch received = new CountDownLatch(1);
	final MutableClock clock = new MutableClock();
	MlDsaJwks jwks;

	static class MutableClock extends Clock {
		volatile Instant now = Instant.parse("2026-01-01T00:00:00Z");

		void advance(Duration duration) {
			now = now.plus(duration);
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}
	}

	@BeforeEach
	void startServer() throws Exception {
		handlers = Executors.newCachedThreadPool();
		server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
		server.setExecutor(handlers);
		server.createContext("/", exchange -> {
			requests.incrementAndGet();
			received.countDown();
			try {
				if (!delay.isZero()) release.await(delay.toMillis(), TimeUnit.MILLISECONDS);
				var bytes = body.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().set("Content-Type", "application/json");
				exchange.sendResponseHeaders(200, bytes.length);
				try (var output = exchange.getResponseBody()) {
					output.write(bytes);
				}
			} catch (Exception e) {
				exchange.close();
			}
		});
		server.start();
		var factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(READ_TIMEOUT);
		factory.setReadTimeout(READ_TIMEOUT);
		jwks = new MlDsaJwks("@test", "http://localhost:" + server.getAddress().getPort() + "/jwks.json", new RestTemplate(factory), clock);
	}

	@AfterEach
	void stopServer() {
		release.countDown();
		server.stop(0);
		handlers.shutdownNow();
	}

	static JWSHeader header(String alg, String kid) {
		return new JWSHeader.Builder(new JWSAlgorithm(alg)).keyID(kid).build();
	}

	static String keys(String... keys) {
		return "{\"keys\":[" + String.join(",", keys) + "]}";
	}

	static KeyPair generate(String alg) throws Exception {
		return KeyPairGenerator.getInstance(alg).generateKeyPair();
	}

	@Test
	void testAllParameterSets() throws Exception {
		var k44 = generate("ML-DSA-44");
		var k65 = generate("ML-DSA-65");
		var k87 = generate("ML-DSA-87");
		body = keys(akp("a", k44, "ML-DSA-44"), akp("b", k65, "ML-DSA-65"), akp("c", k87, "ML-DSA-87"));

		assertThat(jwks.select(header("ML-DSA-44", "a"))).containsExactly(k44.getPublic());
		assertThat(jwks.select(header("ML-DSA-65", "b"))).containsExactly(k65.getPublic());
		assertThat(jwks.select(header("ML-DSA-87", "c"))).containsExactly(k87.getPublic());
		// A key is only used with the alg it was published for
		assertThat(jwks.select(header("ML-DSA-87", "a"))).isEmpty();
		assertThat(requests).hasValue(1);
	}

	@Test
	void testMalformedEntrySkipped(CapturedOutput output) throws Exception {
		var good = generate("ML-DSA-65");
		body = keys(
			"{\"kty\":\"AKP\",\"alg\":\"ML-DSA-65\",\"kid\":\"bad-pub\",\"pub\":123}",
			"{\"kty\":\"AKP\",\"alg\":\"ML-DSA-65\",\"kid\":42,\"pub\":\"" + akpPub(generate("ML-DSA-65")) + "\"}",
			akp("good", good, "ML-DSA-65"));

		assertThat(jwks.select(header("ML-DSA-65", "good"))).containsExactly(good.getPublic());
		assertThat(output).contains("@test Skipping malformed AKP key bad-pub");
		assertThat(output).contains("@test Skipping malformed AKP key (no kid)");
	}

	static String akpPub(KeyPair pair) {
		var json = akp("x", pair, "ML-DSA-65");
		var start = json.indexOf("\"pub\":\"") + 7;
		return json.substring(start, json.indexOf('"', start));
	}

	@Test
	void testKidMissRefreshThrottled() throws Exception {
		var a = generate("ML-DSA-65");
		var b = generate("ML-DSA-65");
		var c = generate("ML-DSA-65");
		body = keys(akp("a", a, "ML-DSA-65"));
		assertThat(jwks.select(header("ML-DSA-65", "a"))).containsExactly(a.getPublic());
		assertThat(requests).hasValue(1);

		// A kid miss right after a download does not download again
		body = keys(akp("a", a, "ML-DSA-65"), akp("b", b, "ML-DSA-65"));
		assertThat(jwks.select(header("ML-DSA-65", "b"))).isEmpty();
		assertThat(requests).hasValue(1);

		clock.advance(Duration.ofSeconds(29));
		assertThat(jwks.select(header("ML-DSA-65", "b"))).isEmpty();
		assertThat(requests).hasValue(1);

		// After 30s a kid miss refreshes the key set
		clock.advance(Duration.ofSeconds(2));
		assertThat(jwks.select(header("ML-DSA-65", "b"))).containsExactly(b.getPublic());
		assertThat(requests).hasValue(2);

		// A cache hit does not refresh, and a new miss waits for the throttle again
		assertThat(jwks.select(header("ML-DSA-65", "a"))).containsExactly(a.getPublic());
		body = keys(akp("c", c, "ML-DSA-65"));
		assertThat(jwks.select(header("ML-DSA-65", "c"))).isEmpty();
		assertThat(requests).hasValue(2);
		clock.advance(Duration.ofSeconds(31));
		assertThat(jwks.select(header("ML-DSA-65", "c"))).containsExactly(c.getPublic());
		assertThat(requests).hasValue(3);
	}

	@Test
	void testTtlRefresh() throws Exception {
		var a = generate("ML-DSA-65");
		var b = generate("ML-DSA-65");
		body = keys(akp("a", a, "ML-DSA-65"));
		assertThat(jwks.select(header("ML-DSA-65", "a"))).containsExactly(a.getPublic());

		body = keys(akp("b", b, "ML-DSA-65"));
		clock.advance(Duration.ofMinutes(4));
		assertThat(jwks.select(header("ML-DSA-65", "a"))).containsExactly(a.getPublic());
		assertThat(requests).hasValue(1);

		// The key set expires after 5 minutes: rotated keys are picked up
		clock.advance(Duration.ofMinutes(2));
		assertThat(jwks.select(header("ML-DSA-65", "a"))).isEmpty();
		assertThat(jwks.select(header("ML-DSA-65", "b"))).containsExactly(b.getPublic());
		assertThat(requests).hasValue(2);
	}

	@Test
	void testHangingEndpointServesCachedKeys() throws Exception {
		var a = generate("ML-DSA-65");
		body = keys(akp("a", a, "ML-DSA-65"));
		assertThat(jwks.select(header("ML-DSA-65", "a"))).containsExactly(a.getPublic());

		// The IdP hangs well past the read timeout
		delay = Duration.ofSeconds(30);
		received = new CountDownLatch(1);
		clock.advance(Duration.ofMinutes(6));
		var pool = Executors.newFixedThreadPool(8);
		try {
			var refresher = pool.submit(() -> jwks.select(header("ML-DSA-65", "a")));
			assertThat(received.await(5, TimeUnit.SECONDS)).isTrue();

			// Other validations are served from the cache while the refresh is stuck
			var start = System.nanoTime();
			var others = new ArrayList<java.util.concurrent.Future<?>>();
			for (var i = 0; i < 20; i++) {
				var kid = i % 2 == 0 ? "a" : "missing";
				others.add(pool.submit(() -> jwks.select(header("ML-DSA-65", kid))));
			}
			for (var f : others) f.get(500, TimeUnit.MILLISECONDS);
			assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(READ_TIMEOUT);
			assertThat(refresher.isDone()).isFalse();

			// The stuck refresh times out and serves the stale keys
			assertThat(refresher.get(5, TimeUnit.SECONDS)).containsExactly(a.getPublic());
			assertThat(requests).hasValue(2);
		} finally {
			pool.shutdownNow();
		}

		// A failed refresh is throttled: the next calls keep serving the stale keys without downloading
		assertThat(jwks.select(header("ML-DSA-65", "a"))).containsExactly(a.getPublic());
		assertThat(requests).hasValue(2);
	}

	@Test
	void testHangingEndpointWithoutCacheFails() throws Exception {
		body = keys(akp("a", generate("ML-DSA-65"), "ML-DSA-65"));
		delay = Duration.ofSeconds(30);

		var start = System.nanoTime();
		assertThatThrownBy(() -> jwks.select(header("ML-DSA-65", "a"))).isInstanceOf(KeySourceException.class);
		assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(READ_TIMEOUT.multipliedBy(3));
		// Throttled: fails fast without another download
		assertThatThrownBy(() -> jwks.select(header("ML-DSA-65", "a"))).isInstanceOf(KeySourceException.class);
		assertThat(requests).hasValue(1);
	}
}
