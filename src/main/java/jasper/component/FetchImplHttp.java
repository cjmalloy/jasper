package jasper.component;

import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import jasper.errors.NotFoundException;
import jasper.errors.ScrapeProtocolException;
import jasper.security.HostCheck;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HttpHeaders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.Locale;

import static jasper.domain.proj.HasTags.hasMatchingTag;
import static jasper.plugin.Pull.getPull;
import static org.apache.hc.core5.http.io.entity.EntityUtils.consumeQuietly;

@Profile("proxy")
@Component
public class FetchImplHttp implements Fetch {
	private static final Logger logger = LoggerFactory.getLogger(FetchImplHttp.class);

	@Autowired
	HostCheck hostCheck;

	@Autowired
	ConfigCache configs;

	@Autowired
	HttpClientFactory httpClientFactory;

	@Autowired
	Replicator replicator;

	@Autowired
	TorrentFetch torrentFetch;

	@Bulkhead(name = "fetch")
	public FileRequest doScrape(String url, String origin) throws IOException {
		var remote = configs.getRemote(origin);
		var pull = getPull(remote);
		if (url.startsWith("cache:") || pull.isCacheProxy()) {
			if (hasMatchingTag(remote, "+plugin/error")) return null;
			if (remote == null) {
				logger.warn("{} Can't find remote for cache {}", origin, url);
				return null;
			}
			return replicator.fetch(url, remote);
		}
		if (url.startsWith("magnet:")) {
			return torrentFetch.fetch(url);
		}
		if (url.startsWith("http:") || url.startsWith("https:")) {
			return wrap(doWebScrape(url));
		}
		throw new ScrapeProtocolException(url.contains(":") ? url.substring(0, url.indexOf(":")) : "unknown");
	}

	private WebResponse doWebScrape(String url) throws IOException {
		logger.debug("Starting request to {}", url);
		var uri = URI.create(url);
		if (!hostCheck.validHost(uri)) {
			logger.info("Invalid host {}", uri.getHost());
			throw new NotFoundException("Invalid host.");
		}
		var request = new HttpGet(uri);
		request.setHeader(HttpHeaders.USER_AGENT, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/100.0.4896.75 Safari/537.36");
		var context = HttpClientContext.create();
		var res = httpClientFactory.getClient().executeOpen(null, request, context);
		if (res.getEntity() == null) {
			res.close();
			return null;
		}
		logger.debug("Request completed {}", url);
		var redirects = context.getRedirectLocations();
		var finalUri = redirects == null || redirects.size() == 0 ? uri : redirects.get(redirects.size() - 1);
		return new WebResponse(finalUri, res);
	}

	private FileRequest wrap(WebResponse webResponse) throws IOException {
		if (webResponse == null) return null;
		var res = webResponse.response();
		var header = res.getFirstHeader(HttpHeaders.CONTENT_TYPE);
		var mimeType = header == null ? null : header.getValue();
		var path = webResponse.uri().getPath();
		if (mimeType != null && "application/x-bittorrent".equalsIgnoreCase(mimeType.split(";", 2)[0].trim())
			|| path != null && path.toLowerCase(Locale.ROOT).endsWith(".torrent")) {
			try (res) {
				return torrentFetch.fetch(res.getEntity().getContent());
			}
		}
		return new FileRequest() {
			@Override
			public String getMimeType() {
				return mimeType;
			}

			@Override
			public InputStream getInputStream() throws IOException {
				return new FilterInputStream(res.getEntity().getContent()) {
					@Override
					public void close() throws IOException {
						try {
							super.close();
						} finally {
							res.close();
						}
					}
				};
			}

			@Override
			public void close() throws IOException {
				consumeQuietly(res.getEntity());
				res.close();
			}
		};
	}

	private record WebResponse(URI uri, ClassicHttpResponse response) {}
}
