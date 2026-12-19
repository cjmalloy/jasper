package jasper.component;

import jakarta.annotation.PreDestroy;
import jasper.config.Props;
import jasper.security.Auth;
import jasper.security.HostCheck;
import jasper.security.HostCheck.Service;
import org.apache.commons.io.IOUtils;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.entity.DeflateInputStreamFactory;
import org.apache.hc.client5.http.entity.GZIPInputStreamFactory;
import org.apache.hc.client5.http.entity.InputStreamFactory;
import org.apache.hc.client5.http.impl.DefaultHttpRequestRetryStrategy;
import org.apache.hc.client5.http.impl.DefaultRedirectStrategy;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.hc.core5.http.Method;
import org.apache.hc.core5.http.ProtocolException;
import org.apache.hc.core5.http.impl.io.HttpRequestExecutor;
import org.apache.hc.core5.http.io.HttpClientConnection;
import org.apache.hc.core5.http.io.HttpResponseInformationCallback;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.eclipse.jetty.client.DuplexConnectionPool;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.transport.HttpClientTransportOverHTTP;
import org.eclipse.jetty.ee11.websocket.jakarta.client.JakartaWebSocketClientContainer;
import org.eclipse.jetty.http.HttpCookieStore;
import org.eclipse.jetty.util.component.LifeCycle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.ScopeNotActiveException;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.sockjs.client.RestTemplateXhrTransport;
import org.springframework.web.socket.sockjs.client.SockJsClient;
import org.springframework.web.socket.sockjs.client.WebSocketTransport;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static jasper.domain.proj.HasOrigin.formatOrigin;

@Component
public class HttpClientFactory {
	private static final Logger logger = LoggerFactory.getLogger(HttpClientFactory.class);

	@Autowired
	Props props;

	@Autowired
	Auth auth;

	@Autowired
	HostCheck hostCheck;

	enum Pool {
		PARALLEL(Service.GENERAL), SERIAL(Service.GENERAL), JASPER(Service.JASPER), SCIM(Service.SCIM),
		LOCAL(null), OPERATOR_IDENTITY(Service.OPERATOR_IDENTITY);

		final Service service;

		Pool(Service service) {
			this.service = service;
		}
	}
	record PoolKey(String tenantId, Pool pool) {}
	private final Map<PoolKey, PoolingHttpClientConnectionManager> managers = new ConcurrentHashMap<>();
	private final Map<PoolKey, CloseableHttpClient> clients = new ConcurrentHashMap<>();
	private final Map<Pool, JakartaWebSocketClientContainer> webSockets = new ConcurrentHashMap<>();

	@Scheduled(fixedDelay = 30, initialDelay = 1, timeUnit = TimeUnit.MINUTES)
	public void logStats() {
		for (var entry : managers.entrySet()) {
			var manager = entry.getValue();
			var stats = manager.getTotalStats();
			logger.info("HTTP Connection Pool: {} ({} {}): Leased={}, Available={}, Pending={}, Max={}",
				formatOrigin(entry.getKey().tenantId),
				entry.getKey().pool(),
				manager.getDefaultMaxPerRoute(),
				stats.getLeased(),
				stats.getAvailable(),
				stats.getPending(),
				stats.getMax());
			manager.getRoutes().forEach(route -> {
				var routeStats = manager.getStats(route);
				if (routeStats.getLeased() > 0) {
					logger.debug("{}  Route {}: Leased={}, Available={}",
						formatOrigin(entry.getKey().tenantId),
						route,
						routeStats.getLeased(),
						routeStats.getAvailable());
				}
			});
		}
	}

	@Scheduled(fixedDelay = 30, timeUnit = TimeUnit.SECONDS)
	public void evictIdleConnections() {
		managers.values().forEach(manager -> {
			manager.closeExpired();
			manager.closeIdle(TimeValue.ofSeconds(30));
		});
	}

	public CloseableHttpClient getSerialClient(Service service) {
		return getOrCreateClientForTenant(getCurrentTenant(), switch (service) {
			case GENERAL -> Pool.SERIAL;
			case JASPER -> Pool.JASPER;
			case SCIM -> Pool.SCIM;
			case OPERATOR_IDENTITY -> Pool.OPERATOR_IDENTITY;
		});
	}

	public CloseableHttpClient getClient() {
		return getOrCreateClientForTenant(getCurrentTenant(), Pool.PARALLEL);
	}

	/**
	 * Only for scoped Jasper requests to the local server or an SSH forward.
	 */
	public CloseableHttpClient getLocalClient() {
		return getOrCreateClientForTenant(getCurrentTenant(), Pool.LOCAL);
	}

	public SockJsClient getSockJsClient(TunnelClient.Reservation proxy) {
		var pool = proxy.tunneled() ? Pool.LOCAL : Pool.JASPER;
		var container = webSockets.computeIfAbsent(pool, this::createWebSocketContainer);
		var socks = new SockJsClient(List.of(new WebSocketTransport(new StandardWebSocketClient(container))));
		var http = getOrCreateClientForTenant(getCurrentTenant(), pool);
		socks.setInfoReceiver(new RestTemplateXhrTransport(new RestTemplate(new HttpComponentsClientHttpRequestFactory(http))));
		return socks;
	}

	private JakartaWebSocketClientContainer createWebSocketContainer(Pool pool) {
		// Keep the original authority for Host and TLS, but connect only to checked addresses.
		var transport = new HttpClientTransportOverHTTP(1);
		transport.setConnectionPoolFactory(destination -> {
			var connections = new DuplexConnectionPool(destination, destination.getHttpClient().getMaxConnectionsPerDestination());
			connections.setMaxUsage(1);
			return connections;
		});
		var client = new HttpClient(transport);
		client.setFollowRedirects(false);
		client.setHttpCookieStore(new HttpCookieStore.Empty());
		client.setSocketAddressResolver((host, port, context, promise) -> {
			try {
				promise.succeeded(Arrays.stream(resolve(pool, host)).map(a -> new InetSocketAddress(a, port)).toList());
			} catch (UnknownHostException e) {
				promise.failed(e);
			}
		});
		var container = new JakartaWebSocketClientContainer(client);
		LifeCycle.start(container);
		return container;
	}

	private InetAddress[] resolve(Pool pool, String host) throws UnknownHostException {
		if (pool == Pool.LOCAL) {
			if (!"localhost".equals(host)) throw new HostCheck.InvalidHostException(host);
			return new InetAddress[]{ InetAddress.getByName("127.0.0.1"), InetAddress.getByName("::1") };
		}
		return hostCheck.resolve(pool.service, host);
	}

	private String getCurrentTenant() {
		try {
			return auth.getOrigin();
		} catch (ScopeNotActiveException e) {
			return props.getOrigin();
		}
	}

	/**
	 * A per-request config replaces the client default, so start from this to keep the timeouts.
	 */
	public static final RequestConfig DEFAULT_REQUEST_CONFIG = RequestConfig.custom()
		.setConnectionRequestTimeout(Timeout.ofSeconds(30))
		.setResponseTimeout(Timeout.ofMinutes(5))
		.build();

	static boolean sameOrigin(URI a, URI b) {
		if (a.getScheme() == null || a.getHost() == null || b.getHost() == null) return false;
		return a.getScheme().equalsIgnoreCase(b.getScheme())
			&& a.getHost().equalsIgnoreCase(b.getHost())
			&& port(a) == port(b);
	}

	private static int port(URI uri) {
		if (uri.getPort() != -1) return uri.getPort();
		return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : "http".equalsIgnoreCase(uri.getScheme()) ? 80 : -1;
	}

	private CloseableHttpClient getOrCreateClientForTenant(String tenantId, Pool pool) {
		var key = new PoolKey(tenantId, pool);
		return clients.computeIfAbsent(key, id -> {
			var cm = managers.computeIfAbsent(id, tid -> {
				var builder = PoolingHttpClientConnectionManagerBuilder.create()
					.setMaxConnTotal(100)
					.setMaxConnPerRoute(pool == Pool.PARALLEL ? 4 : 1)
					.setDefaultConnectionConfig(ConnectionConfig.custom()
						.setConnectTimeout(Timeout.ofMinutes(5))
						.setSocketTimeout(Timeout.ofMinutes(5))
						.build());
				builder.setDnsResolver(new SystemDefaultDnsResolver() {
					@Override
					public InetAddress[] resolve(String host) throws UnknownHostException {
						return HttpClientFactory.this.resolve(pool, host);
					}
				});
				return builder.build();
			});

			// Don't advertise additional codecs just because Commons Compress is on the classpath.
			var decoders = new LinkedHashMap<String, InputStreamFactory>();
			decoders.put("gzip", GZIPInputStreamFactory.getInstance());
			decoders.put("deflate", DeflateInputStreamFactory.getInstance());
			var builder = HttpClients.custom()
				.setContentDecoderRegistry(decoders)
				.setConnectionManager(cm)
				.setConnectionManagerShared(true)
				.setDefaultRequestConfig(DEFAULT_REQUEST_CONFIG)
				.disableCookieManagement()
				.disableConnectionState()
				// Match HC4: don't retry on 429/503, which could replay non-idempotent writes.
				.setRetryStrategy(new DefaultHttpRequestRetryStrategy() {
					@Override
					public boolean retryRequest(HttpResponse response, int execCount, HttpContext context) {
						return false;
					}
				})
				.setRedirectStrategy(new DefaultRedirectStrategy() {
					// Match HC4: only 303 redirects other methods, so POSTs aren't silently turned into GETs.
					@Override
					public boolean isRedirected(HttpRequest request, HttpResponse response, HttpContext context) throws ProtocolException {
						if (pool == Pool.LOCAL || pool == Pool.OPERATOR_IDENTITY) return false;
						if (!super.isRedirected(request, response, context)) return false;
						// SCIM requests carry credentials, so only follow reads (same-origin is enforced in getLocationURI).
						if (pool == Pool.SCIM) return Method.GET.isSame(request.getMethod()) || Method.HEAD.isSame(request.getMethod());
						if (response.getCode() == HttpStatus.SC_SEE_OTHER) return true;
						return Method.GET.isSame(request.getMethod()) || Method.HEAD.isSame(request.getMethod());
					}

					@Override
					public URI getLocationURI(HttpRequest request, HttpResponse response, HttpContext context) throws HttpException {
						var location = super.getLocationURI(request, response, context);
						if (!hostCheck.validHost(pool.service, location)) throw new ProtocolException("Invalid redirect host.");
						if (pool == Pool.SCIM) {
							try {
								if (!sameOrigin(request.getUri(), location)) throw new ProtocolException("Cross-origin SCIM redirect.");
							} catch (URISyntaxException e) {
								throw new ProtocolException("Invalid SCIM request URI.", e);
							}
						}
						return location;
					}
				});
			if (pool.service != null) {
				// A pooled socket may still point at a private address after DNS and policy change.
				builder.setRequestExecutor(new HttpRequestExecutor() {
					@Override
					public ClassicHttpResponse execute(ClassicHttpRequest request, HttpClientConnection connection,
							HttpResponseInformationCallback callback, HttpContext context) throws IOException, HttpException {
						var host = HttpClientContext.cast(context).getHttpRoute().getTargetHost().getHostName();
						if (!(connection.getRemoteAddress() instanceof InetSocketAddress peer) || peer.isUnresolved()) {
							throw new HostCheck.InvalidHostException(host);
						}
						hostCheck.checkAddresses(pool.service, host, peer.getAddress());
						return super.execute(request, connection, callback, context);
					}
				});
			}
			return builder.build();
		});
	}

	@PreDestroy
	public void cleanup() {
		webSockets.values().forEach(container -> LifeCycle.stop(container));
		clients.values().forEach(IOUtils::closeQuietly);
		managers.values().forEach(PoolingHttpClientConnectionManager::close);
	}
}
