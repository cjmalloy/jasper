package jasper.component.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;

import java.net.URLDecoder;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.commons.lang3.StringUtils.isBlank;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record LambdaRequest(
	String httpMethod,
	String path,
	Map<String, String> queryStringParameters,
	Map<String, String> headers,
	String body,
	@JsonProperty("isBase64Encoded") boolean isBase64Encoded
) {
	private static final Set<String> TEXT_TYPES = Set.of("json", "xml", "yaml", "javascript", "x-www-form-urlencoded");

	public String header(String name) {
		if (headers == null) return null;
		return headers.entrySet().stream()
			.filter(e -> e.getKey().equalsIgnoreCase(name))
			.map(Map.Entry::getValue)
			.findFirst().orElse(null);
	}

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
			empty ? null : text ? new String(body) : Base64.getEncoder().encodeToString(body),
			!empty && !text);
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
}
