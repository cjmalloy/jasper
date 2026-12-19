package jasper.security.jwt;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import jasper.component.ConfigCache;
import jasper.config.Config.SecurityConfig;
import jasper.config.Props;
import jasper.management.SecurityMetersService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.client.RestTemplate;

import javax.crypto.spec.SecretKeySpec;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static jasper.domain.proj.HasOrigin.formatOrigin;
import static jasper.domain.proj.HasOrigin.isSubOrigin;
import static jasper.domain.proj.Tag.tagOrigin;
import static jasper.util.Logging.getMessage;
import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.isNotBlank;

public class TokenProviderImpl extends IdpTokenProvider {
	private final Logger logger = LoggerFactory.getLogger(TokenProviderImpl.class);

	private static final String INVALID_JWT_TOKEN = "Invalid JWT token.";

	Map<String, JwtDecoder> jwtDecoders = new ConcurrentHashMap<>();
	AtomicLong securityGeneration = new AtomicLong();

	private final SecurityMetersService securityMetersService;
	private final RestTemplate restTemplate;

	public TokenProviderImpl(Props props, ConfigCache caches, SecurityMetersService securityMetersService, RestTemplate restTemplate) {
		super(props, caches);
		this.securityMetersService = securityMetersService;
		this.restTemplate = restTemplate;
		caches.securityUpdate(origin -> {
			securityGeneration.incrementAndGet();
			jwtDecoders.keySet().removeIf(k -> isSubOrigin(origin, tagOrigin(k)));
		});
	}

	@Override
	boolean supports(SecurityConfig idp) {
		return "jwt".equals(idp.getMode()) || "jwks".equals(idp.getMode());
	}

	@Override
	RuntimeException invalidToken(String message) {
		return new BadJwtException(message);
	}

	@Override
	Authentication getAuthentication(String token, String origin, SecurityConfig idp) {
		var decoder = getDecoder(origin, idp.getIdp());
		if (decoder == null) throw new BadJwtException("No client for origin " + formatOrigin(origin) + " in security settings");
		return authenticate(new Claims(decoder.decode(token).getClaims()), origin, idp);
	}

	JwtDecoder getDecoder(String origin) {
		return getDecoder(origin, "_config/security");
	}

	JwtDecoder getDecoder(String origin, String idp) {
		var generation = securityGeneration.get();
		var key = idp + origin;
		var decoder = jwtDecoders.computeIfAbsent(key, k -> buildDecoder(idpSettings(origin, idp)));
		// Settings changed while building: removeIf may have missed the pending entry
		if (generation != securityGeneration.get()) jwtDecoders.remove(key, decoder);
		return decoder;
	}

	private JwtDecoder buildDecoder(SecurityConfig security) {
		if (security == null) return null;
		switch (security.getMode()) {
			case "jwt":
				var secret = security.getSecretBytes();
				return noClockSkew(NimbusJwtDecoder
					.withSecretKey(new SecretKeySpec(secret, "HmacSHA512"))
					.macAlgorithm(MacAlgorithm.HS512)
					.jwtProcessorCustomizer(p -> p.setJWSKeySelector(new JWSVerificationKeySelector<SecurityContext>(
						Set.of(JWSAlgorithm.HS256, JWSAlgorithm.HS384, JWSAlgorithm.HS512),
						new ImmutableSecret<>(secret))))
					.build());
			case "jwks":
				return noClockSkew(NimbusJwtDecoder
					.withJwkSetUri(security.getJwksUri())
					.restOperations(restTemplate)
					.jwsAlgorithms(algs -> algs.addAll(List.of(SignatureAlgorithm.RS256, SignatureAlgorithm.RS384, SignatureAlgorithm.RS512)))
					.build());
			default:
				return null;
		}
	}

	private static NimbusJwtDecoder noClockSkew(NimbusJwtDecoder decoder) {
		decoder.setJwtValidator(JwtValidators.createDefaultWithValidators(new JwtTimestampValidator(Duration.ZERO)));
		return decoder;
	}

	@Override
	boolean validateToken(String authToken, String origin, SecurityConfig security) {
		try {
			var decoder = getDecoder(origin, security.getIdp());
			if (decoder == null) {
				logger.error("{} No client for origin {} in security settings ({})", origin, formatOrigin(origin), security.getIdp());
				return false;
			}
			var jwt = decoder.decode(authToken);
			var audience = jwt.getAudience();
			if (isBlank(security.getClientId()) &&
				audience != null &&
				(!audience.contains("") || !audience.isEmpty())) {
				securityMetersService.trackTokenInvalidAudience();
				logger.trace(INVALID_JWT_TOKEN + " Invalid Audience");
			} else if (isNotBlank(security.getClientId()) &&
				(audience == null || !audience.contains(security.getClientId()) || audience.size() != 1)) {
				// TODO: add method to whitelist extra audiences
				securityMetersService.trackTokenInvalidAudience();
				logger.trace(INVALID_JWT_TOKEN + " Invalid Audience");
			} else if (isNotBlank(security.getVerifiedEmailClaim()) && jwt.getClaims().getOrDefault(security.getVerifiedEmailClaim(), Boolean.FALSE).equals(false)) {
				securityMetersService.trackUnverifiedEmail();
				logger.trace(INVALID_JWT_TOKEN + " Email is not verified");
			} else {
				return true;
			}
		} catch (JwtValidationException e) {
			if (e.getErrors().stream().anyMatch(err -> err.getDescription() != null && err.getDescription().contains("expired"))) {
				securityMetersService.trackTokenExpired();
			}
			logger.trace(INVALID_JWT_TOKEN, e);
		} catch (BadJwtException e) {
			var message = getMessageChain(e);
			if (message.contains("Invalid signature")) {
				securityMetersService.trackTokenInvalidSignature();
			} else if (message.contains("Another algorithm expected") || message.contains("Unsupported") || message.contains("not a valid JSON")) {
				securityMetersService.trackTokenUnsupported();
			} else {
				securityMetersService.trackTokenMalformed();
			}
			logger.trace(INVALID_JWT_TOKEN, e);
		} catch (JwtException e) {
			logger.trace(INVALID_JWT_TOKEN, e);
		} catch (IllegalArgumentException e) {
			logger.error("{} Token validation error {}", origin, getMessage(e));
		}
        return false;
	}

	private static String getMessageChain(Throwable e) {
		var sb = new StringBuilder();
		while (e != null) {
			if (e.getMessage() != null) sb.append(e.getMessage()).append(" ");
			e = e.getCause();
		}
		return sb.toString();
	}
}
