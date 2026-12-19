package jasper.security.jwt;

import jasper.component.ConfigCache;
import jasper.config.Config.SecurityConfig;
import jasper.config.Props;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;

import java.util.ArrayList;
import java.util.List;

import static jasper.domain.proj.HasOrigin.formatOrigin;
import static org.apache.commons.lang3.StringUtils.isNotBlank;
import static org.springframework.util.StringUtils.hasText;

/**
 * Validates tokens against each identity provider of the origin: the _config/security
 * settings and the _config/security/* identity providers.
 */
public abstract class IdpTokenProvider extends AbstractTokenProvider {
	private final Logger logger = LoggerFactory.getLogger(IdpTokenProvider.class);

	IdpTokenProvider(Props props, ConfigCache configs) {
		super(props, configs);
	}

	/**
	 * The identity providers supported by this token provider.
	 */
	abstract boolean supports(SecurityConfig idp);

	/**
	 * Validate the token with this identity provider.
	 */
	abstract boolean validateToken(String token, String origin, SecurityConfig idp);

	/**
	 * Authenticate a token validated by this identity provider.
	 */
	abstract Authentication getAuthentication(String token, String origin, SecurityConfig idp);

	/**
	 * All identity providers of the origin: the _config/security settings if they have a mode,
	 * followed by the _config/security/* identity providers.
	 */
	List<SecurityConfig> identityProviders(String origin) {
		var result = new ArrayList<SecurityConfig>();
		var security = configs.security(origin);
		if (isNotBlank(security.getMode())) result.add(security);
		result.addAll(configs.identityProviders(origin));
		return result;
	}

	/**
	 * Look up the current settings of an identity provider by template tag.
	 */
	SecurityConfig idpSettings(String origin, String idp) {
		if ("_config/security".equals(idp)) return configs.security(origin);
		return configs.identityProviders(origin).stream()
			.filter(i -> idp.equals(i.getIdp()))
			.findFirst()
			.orElse(null);
	}

	/**
	 * Thrown when no identity provider validates the token.
	 */
	RuntimeException invalidToken(String message) {
		return new BadCredentialsException(message);
	}

	/**
	 * The first supported identity provider that validates the token, or null.
	 */
	SecurityConfig identityProvider(String token, String origin) {
		var supported = false;
		for (var idp : identityProviders(origin)) {
			if (!supports(idp)) continue;
			supported = true;
			if (validateToken(token, origin, idp)) return idp;
		}
		if (!supported) logger.error("{} No client for origin {} in security settings", origin, formatOrigin(origin));
		return null;
	}

	@Override
	public boolean validateToken(String token, String origin) {
		if (!hasText(token)) return false;
		return identityProvider(token, origin) != null;
	}

	@Override
	public Authentication getAuthentication(String token, String origin) {
		var idp = identityProvider(token, origin);
		if (idp == null) throw invalidToken("No identity provider for origin " + formatOrigin(origin) + " validated the token");
		return getAuthentication(token, origin, idp);
	}
}
