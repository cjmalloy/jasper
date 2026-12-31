package jasper.web.rest;

import feign.FeignException;
import jasper.client.JasperClient;
import jasper.errors.NotFoundException;
import jasper.plugin.Cache;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static jasper.client.JasperClient.jasperHeaders;
import static org.apache.commons.io.IOUtils.copyLarge;
import static org.apache.commons.lang3.StringUtils.isNotBlank;

final class CacheResponse {
	private static final Pattern RANGE = Pattern.compile("bytes=(\\d*)-(\\d*)");

	static ResponseEntity<StreamingResponseBody> forward(JasperClient client, URI uri, WebRequest request,
			String url, String origin, boolean thumbnail, Cache cache, HttpHeaders headers) throws IOException {
		var range = request.getHeader(HttpHeaders.RANGE);
		var outgoing = new HashMap<>(jasperHeaders(request));
		if (range != null) outgoing.put(HttpHeaders.RANGE, range);
		var response = client.streamCache(uri, outgoing, url, origin, thumbnail);
		try {
			var status = response.status();
			if (status == 404) throw new NotFoundException(url);
			if (status != 200 && status != 206 && status != 416) throw FeignException.errorStatus("streamCache", response);
			var upstream = new HttpHeaders();
			response.headers().forEach((name, values) -> values.forEach(value -> upstream.add(name, value)));
			if (status == 206 || status == 416) {
				var contentRange = upstream.getFirst(HttpHeaders.CONTENT_RANGE);
				if (contentRange != null) headers.set(HttpHeaders.CONTENT_RANGE, contentRange);
				if (status == 416) {
					response.close();
					return ResponseEntity.status(416).headers(headers).build();
				}
			}
			// A partial response is already positioned; never apply the client's range twice.
			var length = response.body() == null ? 0L : upstream.getContentLength();
			if (status == 200 && length < 0 && cache != null && cache.getContentLength() != null) length = cache.getContentLength();
			var type = upstream.getContentType();
			if (type == null && cache != null && isNotBlank(cache.getMimeType())) type = MediaType.parseMediaType(cache.getMimeType());
			var stream = response.body() == null ? InputStream.nullInputStream() : response.body().asInputStream();
			return stream(stream, response, status, range, length, type, headers);
		} catch (IOException | RuntimeException e) {
			response.close();
			throw e;
		}
	}

	static ResponseEntity<StreamingResponseBody> local(InputStream input, Cache cache, String range, HttpHeaders headers) throws IOException {
		try {
			var length = cache != null && cache.getContentLength() != null ? cache.getContentLength() : -1L;
			var type = cache != null && isNotBlank(cache.getMimeType()) ? MediaType.parseMediaType(cache.getMimeType()) : null;
			return stream(input, input, 200, range, length, type, headers);
		} catch (IOException | RuntimeException e) {
			input.close();
			throw e;
		}
	}

	private static ResponseEntity<StreamingResponseBody> stream(InputStream input, Closeable owner, int status, String range,
			long length, MediaType type, HttpHeaders headers) throws IOException {
		headers.set(HttpHeaders.ACCEPT_RANGES, length >= 0 || status == 206 ? "bytes" : "none");
		var match = range != null ? RANGE.matcher(range) : null;
		long offset = 0;
		long count = length;
		if (status == 200 && length >= 0 && match != null && match.matches()) {
			try {
				var start = match.group(1).isEmpty() ? Math.max(0, length - Long.parseLong(match.group(2))) : Long.parseLong(match.group(1));
				var end = match.group(1).isEmpty() || match.group(2).isEmpty() ? length - 1 : Math.min(length - 1, Long.parseLong(match.group(2)));
				if (start > end) {
					owner.close();
					return ResponseEntity.status(416).headers(headers).header(HttpHeaders.CONTENT_RANGE, "bytes */" + length).build();
				}
				status = 206;
				headers.set(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + length);
				offset = start;
				count = end - start + 1;
			} catch (NumberFormatException ignored) {
				// Ignore malformed ranges and serve the full representation.
			}
		}
		if (count >= 0) headers.setContentLength(count);
		var skip = offset;
		var limit = count;
		return ResponseEntity.status(status).headers(headers)
			.contentType(type != null ? type : MediaType.APPLICATION_OCTET_STREAM)
			.cacheControl(CacheControl.maxAge(100, TimeUnit.DAYS).cachePrivate())
			.body(output -> {
				try (owner) {
					input.skipNBytes(skip);
					copyLarge(input, output, 0, limit);
				}
			});
	}
}
