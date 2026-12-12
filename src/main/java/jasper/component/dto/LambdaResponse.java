package jasper.component.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Map;

/**
 * AWS Lambda proxy integration response, returned by function and webhook scripts.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LambdaResponse(
	Integer statusCode,
	Map<String, String> headers,
	String body,
	@JsonProperty("isBase64Encoded") boolean isBase64Encoded
) {}
