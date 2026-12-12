package jasper.component.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;

/**
 * Subset of the AWS Lambda proxy integration request, used as the input to function and webhook scripts.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LambdaRequest(
	String httpMethod,
	String path,
	Map<String, String> queryStringParameters,
	Map<String, String> headers,
	String body,
	@JsonProperty("isBase64Encoded") boolean isBase64Encoded,
	RequestContext requestContext
) {
	/**
	 * Copy with only the allowed headers (case-insensitive) and the request context.
	 */
	public LambdaRequest with(List<String> allowedHeaders, RequestContext context) {
		var allowed = allowedHeaders == null ? Set.<String>of() : allowedHeaders.stream().map(String::toLowerCase).collect(toSet());
		var filtered = headers == null ? null : headers.entrySet().stream()
			.filter(e -> allowed.contains(e.getKey().toLowerCase()))
			.collect(toMap(Map.Entry::getKey, Map.Entry::getValue));
		return new LambdaRequest(httpMethod, path, queryStringParameters, filtered, body, isBase64Encoded, context);
	}

	public String header(String name) {
		if (headers == null) return null;
		return headers.entrySet().stream()
			.filter(e -> e.getKey().equalsIgnoreCase(name))
			.map(Map.Entry::getValue)
			.findFirst().orElse(null);
	}

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record RequestContext(String origin, String user, String role) {}
}
