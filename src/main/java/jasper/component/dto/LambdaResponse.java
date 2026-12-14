package jasper.component.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.Base64;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.springframework.http.MediaType.APPLICATION_OCTET_STREAM;
import static org.springframework.http.MediaType.TEXT_PLAIN;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record LambdaResponse(
	Integer statusCode,
	Map<String, String> headers,
	String body,
	@JsonProperty("isBase64Encoded") boolean isBase64Encoded
) {
	/**
	 * Set by the server from the actual body and connection.
	 */
	private static final Set<String> SKIP_HEADERS = Set.of(
		"content-length", "transfer-encoding", "connection", "keep-alive", "upgrade", "trailer", "te");

	public static ResponseEntity<byte[]> response(LambdaResponse response) {
		if (response == null) return ResponseEntity.noContent().build();
		var headers = new HttpHeaders();
		if (response.headers() != null) response.headers().forEach((name, value) -> {
			if (!SKIP_HEADERS.contains(name.toLowerCase())) headers.set(name, value);
		});
		var body = response.body() == null ? null
			: response.isBase64Encoded() ? Base64.getDecoder().decode(response.body())
			: response.body().getBytes(UTF_8);
		if (body != null && headers.getContentType() == null) {
			headers.setContentType(response.isBase64Encoded() ? APPLICATION_OCTET_STREAM : new MediaType(TEXT_PLAIN, UTF_8));
		} else if (body != null && !response.isBase64Encoded() && (headers.getContentType().getCharset() != null || headers.getContentType().getType().equals("text"))) {
			// Text bodies are always encoded as UTF-8
			headers.setContentType(new MediaType(headers.getContentType(), UTF_8));
		}
		var status = response.statusCode() != null ? response.statusCode() : body == null ? 204 : 200;
		return ResponseEntity.status(status).headers(headers).body(body);
	}
}
