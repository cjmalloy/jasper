package jasper.component.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.Base64;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record LambdaResponse(
	Integer statusCode,
	Map<String, String> headers,
	String body,
	@JsonProperty("isBase64Encoded") boolean isBase64Encoded
) {
	public static ResponseEntity<byte[]> response(LambdaResponse response) {
		if (response == null) return ResponseEntity.noContent().build();
		var headers = new HttpHeaders();
		if (response.headers() != null) response.headers().forEach(headers::set);
		var body = response.body() == null ? null
			: response.isBase64Encoded() ? Base64.getDecoder().decode(response.body())
			: response.body().getBytes();
		var status = response.statusCode() != null ? response.statusCode() : body == null ? 204 : 200;
		return ResponseEntity.status(status).headers(headers).body(body);
	}
}
