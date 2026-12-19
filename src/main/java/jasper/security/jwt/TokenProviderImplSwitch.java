package jasper.security.jwt;

import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;

import java.util.List;

import static jasper.domain.proj.HasOrigin.formatOrigin;
import static jasper.security.jwt.IdpTokenProvider.find;

/**
 * Tries each identity provider of the origin with the token provider supporting its mode.
 */
public class TokenProviderImplSwitch implements TokenProvider {

	private final List<IdpTokenProvider> providers;

	public TokenProviderImplSwitch(IdpTokenProvider ...providers) {
		this.providers = List.of(providers);
	}

	@Override
	public boolean validateToken(String token, String origin) {
		return find(providers, token, origin) != null;
	}

	@Override
	public Authentication getAuthentication(String token, String origin) {
		var match = find(providers, token, origin);
		if (match == null) throw new BadCredentialsException("No identity provider for origin " + formatOrigin(origin) + " validated the token");
		return match.authenticate(origin);
	}

	@Override
	public Authentication authenticateToken(String token, String origin) {
		var match = find(providers, token, origin);
		return match == null ? null : match.authenticate(origin);
	}
}
