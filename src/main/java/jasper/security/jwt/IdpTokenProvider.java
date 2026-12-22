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
	private static final Logger logger = LoggerFactory.getLogger(IdpTokenProvider.class);

	/**
	 * A rejected token. Tracking is deferred so a token validated by another identity provider is not counted.
	 * @param specific the token was understood by this identity provider, so the failure is more informative
	 */
	record Failure(boolean specific, Runnable track) {}

	/**
	 * The verified claims, or the failure. Both are null if this identity provider is not configured.
	 */
	record Check(Claims claims, Failure failure) {
		static Check valid(Claims claims) {
			return new Check(claims, null);
		}
		static Check invalid(boolean specific, Runnable track) {
			return new Check(null, new Failure(specific, track));
		}
	}

	record Match(IdpTokenProvider provider, SecurityConfig idp, Claims claims) {
		JwtAuthentication authenticate(String origin) {
			return provider.authenticate(claims, origin, idp);
		}
	}

	IdpTokenProvider(Props props, ConfigCache configs) {
		super(props, configs);
	}

	/**
	 * The identity providers supported by this token provider.
	 */
	abstract boolean supports(SecurityConfig idp);

	/**
	 * Verify the token with this identity provider.
	 */
	abstract Check check(String token, String origin, SecurityConfig idp);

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
	 * Verify the token with the first identity provider that validates it.
	 * Only when all reject it is a single failure tracked, preferring the most specific one.
	 * @return the match, or null
	 */
	static Match find(List<? extends IdpTokenProvider> providers, String token, String origin) {
		if (!hasText(token)) return null;
		var supported = false;
		Failure failure = null;
		for (var idp : providers.getFirst().identityProviders(origin)) {
			for (var provider : providers) {
				if (!provider.supports(idp)) continue;
				supported = true;
				var check = provider.check(token, origin, idp);
				if (check.claims() != null) return new Match(provider, idp, check.claims());
				if (check.failure() != null && (failure == null || !failure.specific() && check.failure().specific())) failure = check.failure();
			}
		}
		if (!supported) logger.error("{} No client for origin {} in security settings", origin, formatOrigin(origin));
		if (failure != null) failure.track().run();
		return null;
	}

	@Override
	public boolean validateToken(String token, String origin) {
		return find(List.of(this), token, origin) != null;
	}

	@Override
	public Authentication getAuthentication(String token, String origin) {
		var match = find(List.of(this), token, origin);
		if (match == null) throw invalidToken("No identity provider for origin " + formatOrigin(origin) + " validated the token");
		return match.authenticate(origin);
	}

	@Override
	public Authentication authenticateToken(String token, String origin) {
		var match = find(List.of(this), token, origin);
		return match == null ? null : match.authenticate(origin);
	}
}
