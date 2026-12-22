package jasper.plugin.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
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
import static jasper.security.AuthoritiesConstants.USER;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Jacksonized @SuperBuilder
@JsonInclude(Include.NON_NULL)
public class Fn extends Script implements Serializable {
	/**
	 * Minimum role to call the function.
	 */
	@Builder.Default
	private String role = ANONYMOUS;
	/**
	 * Tags the user must have write access to, in addition to the role.
	 */
	private List<String> auth;
}
