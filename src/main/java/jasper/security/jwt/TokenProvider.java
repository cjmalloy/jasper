package jasper.security.jwt;

import org.springframework.security.core.Authentication;

public interface TokenProvider {
	boolean validateToken(String jwt, String origin);
	Authentication getAuthentication(String jwt, String origin);

	/**
	 * Validate and authenticate the token in a single pass.
	 * @return the authentication, or null if the token is not valid
	 */
	default Authentication authenticateToken(String jwt, String origin) {
		return validateToken(jwt, origin) ? getAuthentication(jwt, origin) : null;
	}
}
