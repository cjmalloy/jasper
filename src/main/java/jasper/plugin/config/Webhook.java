package jasper.plugin.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.SuperBuilder;
import lombok.extern.jackson.Jacksonized;

import java.io.Serializable;
import java.util.List;

import static jasper.security.AuthoritiesConstants.ANONYMOUS;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Jacksonized @SuperBuilder
@JsonInclude(Include.NON_NULL)
public class Webhook extends Fn implements Serializable {
	/**
	 * The external authentication mode (none, token or hmac).
	 */
	@Builder.Default
	private String mode = "token";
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
}
