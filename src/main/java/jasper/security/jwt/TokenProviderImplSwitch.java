package jasper.security.jwt;

import jasper.component.ConfigCache;
import org.springframework.security.core.Authentication;

/**
 * Picks the SAML or JWT token provider from the security mode of the origin.
 */
public class TokenProviderImplSwitch implements TokenProvider {

	private final ConfigCache configs;
	private final TokenProvider jwt;
	private final TokenProvider saml;

	public TokenProviderImplSwitch(ConfigCache configs, TokenProvider jwt, TokenProvider saml) {
		this.configs = configs;
		this.jwt = jwt;
		this.saml = saml;
	}

	private TokenProvider provider(String origin) {
		return "saml".equals(configs.security(origin).getMode()) ? saml : jwt;
	}

	@Override
	public boolean validateToken(String token, String origin) {
		return provider(origin).validateToken(token, origin);
	}

	@Override
	public Authentication getAuthentication(String token, String origin) {
		return provider(origin).getAuthentication(token, origin);
	}
}
