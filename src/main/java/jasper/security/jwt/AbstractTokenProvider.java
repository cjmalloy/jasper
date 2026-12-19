package jasper.security.jwt;

import jasper.component.ConfigCache;
import jasper.config.Config.SecurityConfig;
import jasper.config.Props;
import jasper.domain.User;
import jasper.domain.proj.Tag;
import jasper.errors.UserTagInUseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import static jasper.domain.User.ROLES;
import static jasper.domain.proj.Tag.localTag;
import static jasper.domain.proj.Tag.matchesPublic;
import static jasper.domain.proj.Tag.prefix;
import static jasper.security.Auth.USER_ROLE_HEADER;
import static jasper.security.Auth.USER_TAG_HEADER;
import static jasper.security.Auth.getHeader;
import static jasper.security.AuthoritiesConstants.ADMIN;
import static jasper.security.AuthoritiesConstants.MOD;
import static jasper.security.AuthoritiesConstants.PRIVATE;
import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.isNotBlank;

public abstract class AbstractTokenProvider implements TokenProvider {
	private final Logger logger = LoggerFactory.getLogger(AbstractTokenProvider.class);

	private static final String[] ROOT_ROLES_ALLOWED = new String[]{ MOD, ADMIN };

	public Props props;

	public ConfigCache configs;

	AbstractTokenProvider(Props props, ConfigCache configs) {
		this.props = props;
		this.configs = configs;
	}

	User getUser(String userTag, Claims claims, String origin, SecurityConfig security) {
		var user = configs.getUser(userTag + origin);
		if (security.isExternalId()) {
			var email = claims.getString(security.getUsernameClaim());
			if (user == null) return configs.createUser(userTag, origin, email);
			if (user.hasExternalId() && configs.getUserByExternalId(origin, email).isEmpty()) {
				// There is no explicit mapping for `email`, but `user` has an explicit mapping,
				// Therefore, the current `userTag` cannot be implicitly mapped to `user`
				logger.warn("{} External ID {} already mapped to user {}", origin, email, userTag);
				throw new UserTagInUseException();
			}
			if (!user.hasExternalId(email)) {
				// After a user is implicitly mapped for the first time, save the external ID to make it explicit
				configs.setExternalId(userTag, origin, email);
			}
		}
		return user;
	}

	Collection<? extends GrantedAuthority> getAuthorities(User user, String origin) {
		var auth = getPartialAuthorities(origin);
		if (user != null && user.getRole() != null) {
			logger.debug("{} User Roles: {}", origin, user.getRole());
			if (ROLES.contains(user.getRole().trim())) {
				auth.add(new SimpleGrantedAuthority(user.getRole().trim()));
			}
		} else {
			logger.debug("No User");
		}
		return auth;
	}

	List<SimpleGrantedAuthority> getPartialAuthorities(String origin) {
		return getPartialAuthorities(origin, configs.security(origin));
	}

	List<SimpleGrantedAuthority> getPartialAuthorities(String origin, SecurityConfig security) {
		var auth = new ArrayList<SimpleGrantedAuthority>();
		auth.add(new SimpleGrantedAuthority(props.getDefaultRole()));
		auth.add(new SimpleGrantedAuthority(security.getDefaultRole()));
		var roleHeader = getHeader(USER_ROLE_HEADER);
		if (props.isAllowUserRoleHeader() && isNotBlank(roleHeader)) {
			logger.debug("{} Header Roles: {}", origin, roleHeader);
			for (var role : roleHeader.trim().trim().split(",")) {
				if (ROLES.contains(role.trim())) {
					auth.add(new SimpleGrantedAuthority(role.trim()));
				}
			}
		}
		return auth;
	}

	/**
	 * Authenticate verified token claims as a user of this origin.
	 */
	JwtAuthentication authenticate(Claims claims, String origin, SecurityConfig security) {
		var principal = getUsername(claims, origin, security);
		User user;
		try {
			user = getUser(localTag(principal), claims, origin, security);
		} catch (UserTagInUseException e) {
			principal = localTag(principal) + "." + (int) Math.floor(Math.random() * 1000) + origin;
			user = getUser(localTag(principal), claims, origin, security);
		}
		logger.debug("{} Token Auth {} ({})", origin, principal, security.getIdp());
		return new JwtAuthentication(principal, user, claims, getAuthorities(claims, user, origin, security), security);
	}

	Collection<? extends GrantedAuthority> getAuthorities(Claims claims, User user, String origin, SecurityConfig security) {
		var auth = getPartialAuthorities(claims, origin, security);
		if (user != null && user.getRole() != null) {
			logger.debug("{} User Roles: {}", origin, user.getRole());
			if (User.ROLES.contains(user.getRole().trim())) {
				auth.add(new SimpleGrantedAuthority(user.getRole().trim()));
			}
		} else {
			logger.debug("{} No User", origin);
		}
		return auth;
	}

	List<SimpleGrantedAuthority> getPartialAuthorities(Claims claims, String origin, SecurityConfig security) {
		var auth = getPartialAuthorities(origin, security);
		var authClaim = claims.getString(security.getAuthoritiesClaim());
		if (isNotBlank(authClaim)) {
			Arrays.stream(authClaim.split(","))
				.filter(r -> !r.isBlank())
				.map(String::trim)
				.map(SimpleGrantedAuthority::new)
				.forEach(auth::add);
		}
		return auth;
	}

	String getUsername(Claims claims, String origin) {
		return getUsername(claims, origin, configs.security(origin));
	}

	String getUsername(Claims claims, String origin, SecurityConfig security) {
		var userTagHeader = getHeader(USER_TAG_HEADER);
		if (isBlank(userTagHeader) || !userTagHeader.matches(User.REGEX)) {
			userTagHeader = "";
		} else {
			userTagHeader = userTagHeader.toLowerCase();
		}
		var principal = claims.getString(security.getUsernameClaim());
		logger.debug("{} User tag set by claim {}: ({})", origin, security.getUsernameClaim(), principal);
		if (props.isAllowUserTagHeader() && isNotBlank(userTagHeader)) {
			principal = userTagHeader;
			logger.debug("{} User tag set by header: {}", origin, principal);
		} else if (security.isExternalId()) {
			var user = configs.getUserByExternalId(origin, principal);
			if (user.isPresent()) {
				logger.debug("{} Username: {} (external ID: {})", origin, user.get().getTag(), principal);
				if (isBlank(userTagHeader)) {
					return user.get().getTag() + origin;
				} else if (matchesPublic(principal, userTagHeader)) {
					logger.debug("{} User tag set by header: {}", origin, userTagHeader);
					return userTagHeader + origin;
				}
			}
		}
		logger.debug("{} Principal: {}", origin, principal);
		if (principal != null && principal.contains("@")) {
			var emailDomain = principal.substring(principal.indexOf("@") + 1);
			principal = principal.substring(0, principal.indexOf("@"));
			if (security.isEmailDomainInUsername() && !emailDomain.equals(security.getRootEmailDomain())) {
				principal = emailDomain + "/" + principal;
			}
		}
		var authorities = getPartialAuthorities(claims, origin, security);
		if (isBlank(principal) ||
			!principal.matches(Tag.QTAG_REGEX) ||
			principal.equals("+user") ||
			principal.equals("_user")) {
			logger.debug("{} Invalid principal {}.", origin, principal);
			if (authorities.stream().noneMatch(a ->
				Arrays.stream(ROOT_ROLES_ALLOWED).anyMatch(r -> a.getAuthority().equals(r)))) {
				// Invalid username and can't fall back to root user
				logger.debug("{} Root role not allowed.", origin);
				return null;
			}
			// The root user has access to every other user.
			// Only assign to mods or higher when username is missing.
			if (!"+user".equals(principal)) {
				// Default to private user if +user is not exactly specified
				principal = "_user";
			}
		} else if (!matchesPublic("+user", principal)) {
			var isPrivate = authorities.stream().map(GrantedAuthority::getAuthority).anyMatch(a -> a.equals(PRIVATE));
			principal = prefix(isPrivate ? "_user" : "+user", principal);
		}
		if (isNotBlank(userTagHeader) && (matchesPublic(principal, userTagHeader) || matchesPublic(security.getDefaultUser(), userTagHeader))) {
			logger.debug("{} User tag set by header: {}", origin, userTagHeader);
			principal = userTagHeader;
		}
		logger.debug("{} Username: {}", origin, principal);
		return principal + origin;
	}
}
