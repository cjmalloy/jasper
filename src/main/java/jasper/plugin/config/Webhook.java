package jasper.plugin.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import lombok.Builder;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.jackson.Jacksonized;

import java.io.Serializable;
import java.util.List;

/**
 * Config of a webhook/ Template, next to the {@link Script} fields.
 */
@Getter
@Setter
@Jacksonized @Builder
@JsonInclude(Include.NON_NULL)
public class Webhook implements Serializable {
	/**
	 * Request authentication: none, token or hmac.
	 */
	@Builder.Default
	private String auth = "token";
	private String secret;
	/**
	 * Header holding the token or signature.
	 */
	private String header;
	/**
	 * Prefix before the token or signature in the header.
	 */
	private String prefix;
	/**
	 * HMAC algorithm of the request body.
	 */
	@Builder.Default
	private String algorithm = "HmacSHA256";
	/**
	 * Encoding of the HMAC signature: hex or base64.
	 */
	@Builder.Default
	private String encoding = "hex";
	/**
	 * Request headers passed to the script (case-insensitive).
	 */
	private List<String> headers;
}
