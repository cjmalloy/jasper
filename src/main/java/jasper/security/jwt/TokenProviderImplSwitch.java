package jasper.security.jwt;

import jasper.config.Config.SecurityConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;

import java.util.List;

import static jasper.domain.proj.HasOrigin.formatOrigin;
import static org.springframework.util.StringUtils.hasText;

/**
 * Tries each identity provider of the origin with the token provider supporting its mode.
 */
public class TokenProviderImplSwitch implements TokenProvider {
	private final Logger logger = LoggerFactory.getLogger(TokenProviderImplSwitch.class);

	private final List<IdpTokenProvider> providers;

	private record Match(IdpTokenProvider provider, SecurityConfig idp) {}

	public TokenProviderImplSwitch(IdpTokenProvider ...providers) {
		this.providers = List.of(providers);
	}

	private Match find(String token, String origin) {
		var supported = false;
		for (var idp : providers.getFirst().identityProviders(origin)) {
			for (var provider : providers) {
				if (!provider.supports(idp)) continue;
				supported = true;
				if (provider.validateToken(token, origin, idp)) return new Match(provider, idp);
			}
		}
		if (!supported) logger.error("{} No client for origin {} in security settings", origin, formatOrigin(origin));
		return null;
	}

	@Override
	public boolean validateToken(String token, String origin) {
		if (!hasText(token)) return false;
		return find(token, origin) != null;
	}

	@Override
	public Authentication getAuthentication(String token, String origin) {
		var match = find(token, origin);
		if (match == null) throw new BadCredentialsException("No identity provider for origin " + formatOrigin(origin) + " validated the token");
		return match.provider.getAuthentication(token, origin, match.idp);
	}
}
