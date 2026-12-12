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
 * Config of a fn/ Template, next to the {@link Script} fields.
 */
@Getter
@Setter
@Jacksonized @Builder
@JsonInclude(Include.NON_NULL)
public class Fn implements Serializable {
	/**
	 * Minimum role to call the function.
	 */
	@Builder.Default
	private String role = "ROLE_USER";
	/**
	 * Tags the user must have write access to, in addition to the role.
	 */
	private List<String> auth;
	/**
	 * Request headers passed to the script (case-insensitive).
	 */
	private List<String> headers;
}
