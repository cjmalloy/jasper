package jasper.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jasper.component.dto.LambdaRequest;
import jasper.component.dto.LambdaResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.commons.lang3.StringUtils.isBlank;

/**
 * Convert between HTTP requests and responses and the Lambda proxy format used by function and webhook scripts.
 */
public final class LambdaHttp {
	private static final ObjectMapper json = new ObjectMapper();
	private static final Set<String> TEXT_TYPES = Set.of("json", "xml", "yaml", "javascript", "x-www-form-urlencoded");
	private static final Set<String> SKIP_HEADERS = Set.of("content-length", "transfer-encoding");

	private LambdaHttp() {}

	/**
	 * Request with all headers (lower case) and no request context.
	 */
	public static LambdaRequest request(HttpServletRequest request, byte[] body) {
		var headers = new LinkedHashMap<String, String>();
		for (var name : Collections.list(request.getHeaderNames())) {
			headers.put(name.toLowerCase(), String.join(",", Collections.list(request.getHeaders(name))));
		}
		LinkedHashMap<String, String> query = null;
		if (!isBlank(request.getQueryString())) {
			query = new LinkedHashMap<>();
			for (var param : request.getQueryString().split("&")) {
				if (param.isEmpty()) continue;
				var kv = param.split("=", 2);
				query.put(URLDecoder.decode(kv[0], UTF_8), kv.length > 1 ? URLDecoder.decode(kv[1], UTF_8) : "");
			}
		}
		var empty = body == null || body.length == 0;
		var text = isText(request.getContentType());
		return new LambdaRequest(
			request.getMethod(),
			request.getRequestURI(),
			query,
			headers,
			empty ? null : text ? new String(body, charset(request.getContentType())) : Base64.getEncoder().encodeToString(body),
			!empty && !text,
			null);
	}

	public static ResponseEntity<byte[]> response(LambdaResponse response) {
		if (response == null) return ResponseEntity.noContent().build();
		var headers = new HttpHeaders();
		if (response.headers() != null) response.headers().forEach((k, v) -> {
			if (!SKIP_HEADERS.contains(k.toLowerCase())) headers.set(k, v);
		});
		var body = response.body() == null ? null
			: response.isBase64Encoded() ? Base64.getDecoder().decode(response.body())
			: response.body().getBytes(charset(headers.getFirst(HttpHeaders.CONTENT_TYPE)));
		if (body != null && headers.getContentType() == null) {
			headers.setContentType(response.isBase64Encoded() ? MediaType.APPLICATION_OCTET_STREAM
				: isJson(response.body()) ? MediaType.APPLICATION_JSON
				: MediaType.TEXT_PLAIN);
		}
		var status = response.statusCode() != null ? response.statusCode() : body == null ? 204 : 200;
		return ResponseEntity.status(status).headers(headers).body(body);
	}

	/**
	 * Declared charset, or UTF-8 when missing or unsupported.
	 */
	private static Charset charset(String contentType) {
		if (isBlank(contentType)) return UTF_8;
		try {
			var charset = MediaType.parseMediaType(contentType).getCharset();
			return charset == null ? UTF_8 : charset;
		} catch (Exception e) {
			return UTF_8;
		}
	}

	private static boolean isText(String contentType) {
		if (isBlank(contentType)) return true;
		try {
			var type = MediaType.parseMediaType(contentType);
			if (type.getType().equals("text")) return true;
			return TEXT_TYPES.stream().anyMatch(t -> type.getSubtype().equals(t) || type.getSubtype().endsWith("+" + t));
		} catch (Exception e) {
			return false;
		}
	}

	private static boolean isJson(String body) {
		if (isBlank(body)) return false;
		try {
			json.readTree(body);
			return true;
		} catch (Exception e) {
			return false;
		}
	}
}
