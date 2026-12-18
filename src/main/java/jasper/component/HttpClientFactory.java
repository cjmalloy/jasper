package jasper.component;

import jakarta.annotation.PreDestroy;
import jasper.config.Props;
import jasper.security.Auth;
import jasper.security.HostCheck;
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
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.http.HttpStatus;
import org.apache.hc.core5.http.Method;
import org.apache.hc.core5.http.ProtocolException;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.ScopeNotActiveException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.LinkedHashMap;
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

	enum Pool { PARALLEL, SERIAL, LOCAL, IDENTITY }
	record PoolKey(String tenantId, Pool pool) {}
	private final Map<PoolKey, PoolingHttpClientConnectionManager> managers = new ConcurrentHashMap<>();
	private final Map<PoolKey, CloseableHttpClient> clients = new ConcurrentHashMap<>();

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

	public CloseableHttpClient getSerialClient() {
		return getOrCreateClientForTenant(getCurrentTenant(), Pool.SERIAL);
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

	public CloseableHttpClient getIdentityClient() {
		return getOrCreateClientForTenant(getCurrentTenant(), Pool.IDENTITY);
	}

	private String getCurrentTenant() {
		try {
			return auth.getOrigin();
		} catch (ScopeNotActiveException e) {
			return props.getOrigin();
		}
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
				// SCIM and OAuth use internal service endpoints configured by the administrator.
				if (pool != Pool.IDENTITY) builder.setDnsResolver(new SystemDefaultDnsResolver() {
					@Override
					public InetAddress[] resolve(String host) throws UnknownHostException {
						if (pool == Pool.LOCAL && "localhost".equals(host)) {
							return new InetAddress[]{ InetAddress.getByName("127.0.0.1"), InetAddress.getByName("::1") };
						}
						return hostCheck.resolve(host);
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
				.setDefaultRequestConfig(RequestConfig.custom()
					.setConnectionRequestTimeout(Timeout.ofSeconds(30))
					.setResponseTimeout(Timeout.ofMinutes(5))
					.build())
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
						if (pool == Pool.LOCAL || pool == Pool.IDENTITY) return false;
						if (!super.isRedirected(request, response, context)) return false;
						if (response.getCode() == HttpStatus.SC_SEE_OTHER) return true;
						return Method.GET.isSame(request.getMethod()) || Method.HEAD.isSame(request.getMethod());
					}

					@Override
					public URI getLocationURI(HttpRequest request, HttpResponse response, HttpContext context) throws HttpException {
						var location = super.getLocationURI(request, response, context);
						if (!hostCheck.validHost(location)) throw new ProtocolException("Invalid redirect host.");
						return location;
					}
				});
			return builder.build();
		});
	}

	@PreDestroy
	public void cleanup() {
		clients.values().forEach(IOUtils::closeQuietly);
		managers.values().forEach(PoolingHttpClientConnectionManager::close);
	}
}
