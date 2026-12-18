package jasper.config;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import jasper.domain.proj.HasTags;
import jasper.repository.spec.QualifiedTag;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.With;

import java.io.Serializable;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static jasper.domain.proj.HasOrigin.nesting;
import static jasper.domain.proj.HasTags.hasCapturingTag;
import static jasper.domain.proj.Tag.matchesTag;
import static jasper.repository.spec.QualifiedTag.selector;
import static jasper.repository.spec.QualifiedTag.tagOriginList;
import static jasper.repository.spec.QualifiedTag.tagOriginSelector;
import static java.lang.Math.min;
import static java.time.Duration.ofNanos;
import static java.util.Comparator.comparingInt;
import static java.util.stream.Collectors.toMap;
import static org.apache.commons.collections4.CollectionUtils.isNotEmpty;
import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.isNotBlank;

public interface Config {
	/**
	 * Root Config installed to _config/server template.
	 * Template will be created with these default values if it does not exist.
	 */
	@Getter
	@Setter
	@Builder
	@With
	@AllArgsConstructor
	@NoArgsConstructor
	@JsonInclude(JsonInclude.Include.NON_NULL)
	class ServerConfig implements Serializable {
		@Builder.Default
		private String emailHost = "jasper.local";
		@Builder.Default
		private int maxSources = 1000;
		/**
		 * Fuzzy/substring trigram (pg_trgm) matching in Ref search.
		 */
		@Builder.Default
		private boolean fuzzySearch = true;
		@Builder.Default
		private List<String> modSeals = List.of("_moderated");
		@Builder.Default
		private List<String> editorSeals = List.of("plugin/qc");
		@Builder.Default
		private List<String> cursorSeals = List.of("seal", "+seal", "_seal");
		/**
		 * Record the editor of each Ref as an audit seal: _seal/user/... or _seal/system/[<worker>/]<timestamp>.
		 */
		@Builder.Default
		private boolean audit = false;
		/**
		 * Whitelist origins to be allowed web access.
		 */
		@Builder.Default
		private List<String> webOrigins = List.of("");
		@JsonIgnore
		@Builder.Default
		private List<QualifiedTag> _webOriginsParsed = null;
		@JsonIgnore
		public List<QualifiedTag> webOriginsParsed() {
			if (webOrigins == null) return null;
			if (_webOriginsParsed == null) _webOriginsParsed = tagOriginList(webOrigins);
			return _webOriginsParsed;
		}
		@JsonIgnore
		public boolean web(String origin) {
			if (webOriginsParsed() == null) return false;
			var target = selector(origin);
			return webOriginsParsed().stream().anyMatch(s -> s.captures(target));
		}
		@Builder.Default
		private int maxReplEntityBatch = 500;
		/**
		 * Whitelist origins to be allowed to open SSH tunnels.
		 */
		@Builder.Default
		private List<String> sshOrigins = List.of("");
		@JsonIgnore
		@Builder.Default
		private List<QualifiedTag> _sshOriginsParsed = null;
		@JsonIgnore
		public List<QualifiedTag> sshOriginsParsed() {
			if (sshOrigins == null) return null;
			if (_sshOriginsParsed == null) _sshOriginsParsed = tagOriginList(sshOrigins);
			return _sshOriginsParsed;
		}
		@JsonIgnore
		public boolean ssh(String origin) {
			if (sshOriginsParsed() == null) return false;
			var target = selector(origin);
			return sshOriginsParsed().stream().anyMatch(s -> s.captures(target) && nesting(origin) == nesting(s.origin));
		}
		/**
		 * Type of generated user and host SSH keys: "ed25519", "ecdsa" or "rsa".
		 */
		@Builder.Default
		private String keyType = "rsa";
		/**
		 * Bits for generated "ecdsa" (256, 384 or 521, default 521) and "rsa" (default 4096) keys.
		 */
		@Builder.Default
		private Integer keySize = null;
		@Builder.Default
		private int maxPushEntityBatch = 5000;
		@Builder.Default
		private int maxPullEntityBatch = 5000;
		/**
		 * Whitelist selectors to run scripts on.
		 * Supports "@*" and "@origin.*" wildcards, matching one nesting level.
		 */
		@Builder.Default
		private List<String> scriptSelectors = List.of("");
		@JsonIgnore
		@Builder.Default
		private List<QualifiedTag> _scriptSelectorsParsed = null;
		@JsonIgnore
		public List<QualifiedTag> scriptSelectorsParsed() {
			if (scriptSelectors == null) return null;
			if (_scriptSelectorsParsed == null) _scriptSelectorsParsed = tagOriginList(scriptSelectors);
			return _scriptSelectorsParsed;
		}
		@JsonIgnore
		public boolean script(String plugin) {
			if (scriptSelectorsParsed() == null) return false;
			return scriptSelectorsParsed().stream().anyMatch(s -> s.captures(tagOriginSelector(plugin + s.origin)));
		}
		@JsonIgnore
		public boolean script(String plugin, String origin) {
			if (scriptSelectorsParsed() == null) return false;
			var target = tagOriginSelector(plugin + origin);
			return scriptSelectorsParsed().stream().anyMatch(s -> s.captures(target) && nesting(origin) == nesting(s.origin));
		}
		@JsonIgnore
		public boolean script(String plugin, HasTags ref) {
			if (ref == null) return false;
			if (ref.getTags() == null) return false;
			if (scriptSelectorsParsed() == null) return false;
			var origin = isBlank(ref.getOrigin()) ? "@" : ref.getOrigin();
			var filtered = ref.getTags().stream().filter(t -> matchesTag(plugin, t)).toList();
			return scriptSelectorsParsed().stream().anyMatch(s -> hasCapturingTag(filtered, origin, s) && nesting(ref.getOrigin()) == nesting(s.origin));
		}
		@JsonIgnore
		public List<String> scriptOrigins(String plugin) {
			if (scriptSelectorsParsed() == null) return List.of();
			return scriptSelectorsParsed().stream().filter(s -> s.captures(tagOriginSelector(plugin + s.origin))).map(s -> s.origin).toList();
		}
		/**
		 * Whitelist script SHA-256 hashes allowed to run. Allows any scripts if empty.
		 */
		@Builder.Default
		private List<String> scriptWhitelist = null;
		/**
		 * Whitelist domains to be allowed to fetch from.
		 */
		@Builder.Default
		private List<String> hostWhitelist = null;
		/**
		 * Blacklist domains to be allowed to fetch from. Takes precedence over domain whitelist.
		 */
		@Builder.Default
		private List<String> hostBlacklist = List.of("*.local");
		/**
		 * Maximum concurrent script executions. Default 100_000.
		 */
		@Builder.Default
		private int maxConcurrentScripts = 100_000;
		/**
		 * Maximum concurrent function executions. Default 100_000.
		 */
		@Builder.Default
		private int maxConcurrentFns = 100_000;
		/**
		 * Maximum concurrent webhook executions. Default 100_000.
		 */
		@Builder.Default
		private int maxConcurrentWebhooks = 100_000;
		/**
		 * Maximum concurrent replication push/pull operations. Default 3.
		 */
		@Builder.Default
		private int maxConcurrentReplication = 3;
		/**
		 * Global maximum HTTP requests (across all origins) every maxRequestsPeriod. Default 500.
		 */
		@Builder.Default
		private int maxRequests = 500;
		/**
		 * Refresh period for the global maxRequests rate limit. Default 500 nanoseconds (effectively unlimited).
		 */
		@Builder.Default
		private Duration maxRequestsPeriod = ofNanos(500);
		/**
		 * Global maximum concurrent HTTP requests (across all origins). Default 500.
		 */
		@Builder.Default
		private int maxConcurrentRequests = 500;
		/**
		 * Maximum concurrent fetch operations (scraping). Default 10.
		 */
		@Builder.Default
		private int maxConcurrentFetch = 10;
		/**
		 * Storage provider for any tenant and namespace not matched by a storage route: "local", "gcs" or "s3".
		 */
		@Builder.Default
		private String storage = "local";
		/**
		 * Bucket for any tenant and namespace not matched by a route. Never served by a CDN.
		 * Required when the storage provider is "gcs" or "s3".
		 */
		@Builder.Default
		private String storageBucket = "";
		/**
		 * Storage routes checked in order. The first route matching both the tenant and namespace is used.
		 */
		@Builder.Default
		private List<StorageRoute> storageRoutes = List.of();

		public ServerConfig wrap(Props props) {
			var wrapped = this;
			var server = props.getOverride().getServer();
			if (isNotBlank(server.getEmailHost())) wrapped = wrapped.withEmailHost(server.getEmailHost());
			if (server.getMaxSources() != null) wrapped = wrapped.withMaxSources(server.getMaxSources());
			if (server.getFuzzySearch() != null) wrapped = wrapped.withFuzzySearch(server.getFuzzySearch());
			if (isNotEmpty(server.getModSeals())) wrapped = wrapped.withModSeals(server.getModSeals());
			if (isNotEmpty(server.getEditorSeals())) wrapped = wrapped.withEditorSeals(server.getEditorSeals());
			if (isNotEmpty(server.getCursorSeals())) wrapped = wrapped.withCursorSeals(server.getCursorSeals());
			if (server.getAudit() != null) wrapped = wrapped.withAudit(server.getAudit());
			if (isNotEmpty(server.getWebOrigins())) wrapped = wrapped.withWebOrigins(server.getWebOrigins());
			if (server.getMaxReplEntityBatch() != null) wrapped = wrapped.withMaxReplEntityBatch(server.getMaxReplEntityBatch());
			if (isNotEmpty(server.getSshOrigins())) wrapped = wrapped.withSshOrigins(server.getSshOrigins());
			if (isNotBlank(server.getKeyType())) wrapped = wrapped.withKeyType(server.getKeyType());
			if (server.getKeySize() != null) wrapped = wrapped.withKeySize(server.getKeySize());
			if (server.getMaxPushEntityBatch() != null) wrapped = wrapped.withMaxPushEntityBatch(server.getMaxPushEntityBatch());
			if (server.getMaxPullEntityBatch() != null) wrapped = wrapped.withMaxPullEntityBatch(server.getMaxPullEntityBatch());
			if (isNotEmpty(server.getScriptSelectors())) wrapped = wrapped.withScriptSelectors(server.getScriptSelectors());
			if (isNotEmpty(server.getScriptWhitelist())) wrapped = wrapped.withScriptWhitelist(server.getScriptWhitelist());
			if (isNotEmpty(server.getHostWhitelist())) wrapped = wrapped.withHostWhitelist(server.getHostWhitelist());
			if (isNotEmpty(server.getHostBlacklist())) wrapped = wrapped.withHostBlacklist(server.getHostBlacklist());
			if (server.getMaxRequests() != null) wrapped = wrapped.withMaxRequests(server.getMaxRequests());
			if (server.getMaxRequestsPeriod() != null) wrapped = wrapped.withMaxRequestsPeriod(server.getMaxRequestsPeriod());
			if (server.getMaxConcurrentRequests() != null) wrapped = wrapped.withMaxConcurrentRequests(server.getMaxConcurrentRequests());
			if (server.getMaxConcurrentScripts() != null) wrapped = wrapped.withMaxConcurrentScripts(server.getMaxConcurrentScripts());
			if (server.getMaxConcurrentFns() != null) wrapped = wrapped.withMaxConcurrentFns(server.getMaxConcurrentFns());
			if (server.getMaxConcurrentWebhooks() != null) wrapped = wrapped.withMaxConcurrentWebhooks(server.getMaxConcurrentWebhooks());
			if (server.getMaxConcurrentReplication() != null) wrapped = wrapped.withMaxConcurrentReplication(server.getMaxConcurrentReplication());
			if (server.getMaxConcurrentFetch() != null) wrapped = wrapped.withMaxConcurrentFetch(server.getMaxConcurrentFetch());
			if (isNotBlank(server.getStorage())) wrapped = wrapped.withStorage(server.getStorage());
			if ("local".equals(server.getStorage())) wrapped = wrapped.withStorageBucket("");
			if (server.getStorageBucket() != null) wrapped = wrapped.withStorageBucket(server.getStorageBucket());
			if (server.getStorageRoutes() != null) wrapped = wrapped.withStorageRoutes(server.getStorageRoutes());
			return wrapped;
		}

		public static ServerConfigBuilder builderFor(String origin) {
			return ServerConfig.builder()
				.webOrigins(List.of(origin))
				.sshOrigins(List.of(origin))
				.scriptSelectors(List.of(isBlank(origin) ? "" : origin));
		}
	}

	/**
	 * Routes a set of tenants and namespaces to a storage provider and bucket.
	 */
	@Getter
	@Setter
	@NoArgsConstructor
	@JsonInclude(JsonInclude.Include.NON_NULL)
	class StorageRoute implements Serializable {
		/**
		 * Storage provider for matching objects: "local", "gcs" or "s3".
		 * Uses the server default storage provider when blank.
		 */
		private String storage = "";
		/**
		 * Bucket to store matching objects in. Required when the storage provider is "gcs" or "s3".
		 */
		private String bucket;
		/**
		 * Namespaces matched by this route. Matches all namespaces when empty.
		 */
		private List<String> namespaces = List.of();
		/**
		 * Tenants matched by this route. Use "default" for the default tenant.
		 * Matches all tenants when empty.
		 */
		private List<String> tenants = List.of();
		/**
		 * Public CDN host serving this bucket. Leave blank if the bucket is not public.
		 */
		private String cdnBaseUrl = "";
	}

	/**
	 * Tenant Config installed to _config/security template in each tenant.
	 */
	@Getter
	@Setter
	@With
	@AllArgsConstructor
	@NoArgsConstructor
	@JsonInclude(JsonInclude.Include.NON_NULL)
	class SecurityConfig implements Serializable {
		/**
		 * Authentication mode (jwt, jwks or saml).
		 */
		private String mode = "";
		/**
		 * Client ID for OAuth2/JWT authentication.
		 */
		private String clientId = "";
		/**
		 * Base64 encoded secret for JWT validation.
		 */
		private String base64Secret = "";
		/**
		 * Plain text secret for JWT validation (alternative to base64Secret).
		 */
		private String secret = "";
		/**
		 * URI to JWKS endpoint for token validation.
		 */
		private String jwksUri = "";
		/**
		 * PEM encoded X.509 certificates of the SAML identity provider for signature validation.
		 */
		private String samlCertificate = "";
		/**
		 * SAML Audience (SP entity ID) required in the assertion. When blank, the assertion must not have an Audience.
		 */
		private String samlAudience = "";
		/**
		 * SAML attribute to use as the username, or NameID for the subject NameID.
		 */
		private String samlUsername = "NameID";
		/**
		 * SAML attribute for verified email status. Must be "true" when set.
		 */
		private String samlVerifiedEmail = "";
		/**
		 * SAML attribute for user authorities/roles.
		 */
		private String samlAuthorities = "auth";
		/**
		 * SAML attribute for read access tags.
		 */
		private String samlReadAccess = "readAccess";
		/**
		 * SAML attribute for write access tags.
		 */
		private String samlWriteAccess = "writeAccess";
		/**
		 * SAML attribute for tag read access.
		 */
		private String samlTagReadAccess = "tagReadAccess";
		/**
		 * SAML attribute for tag write access.
		 */
		private String samlTagWriteAccess = "tagWriteAccess";
		/**
		 * OAuth2 token endpoint.
		 */
		private String tokenEndpoint = "";
		/**
		 * SCIM endpoint for user management.
		 */
		private String scimEndpoint = "";
		/**
		 * JWT claim to use as the username.
		 */
		private String usernameClaim = "sub";
		/**
		 * Enable external ID matching for users.
		 */
		private boolean externalId = false;
		/**
		 * Include email domain in username.
		 */
		private boolean emailDomainInUsername = false;
		/**
		 * Root email domain for the server.
		 */
		private String rootEmailDomain = "";
		/**
		 * JWT claim for verified email status.
		 */
		private String verifiedEmailClaim = "verified_email";
		/**
		 * JWT claim for user authorities/roles.
		 */
		private String authoritiesClaim = "auth";
		/**
		 * JWT claim for read access tags.
		 */
		private String readAccessClaim = "readAccess";
		/**
		 * JWT claim for write access tags.
		 */
		private String writeAccessClaim = "writeAccess";
		/**
		 * JWT claim for tag read access.
		 */
		private String tagReadAccessClaim = "tagReadAccess";
		/**
		 * JWT claim for tag write access.
		 */
		private String tagWriteAccessClaim = "tagWriteAccess";
		/**
		 * Minimum role for basic access.
		 */
		private String minRole = "ROLE_ANONYMOUS";
		/**
		 * Minimum role for writing.
		 */
		private String minWriteRole = "ROLE_VIEWER";
		/**
		 * Minimum role for fetching external resources.
		 */
		private String minFetchRole = "ROLE_USER";
		/**
		 * Minimum role for admin config.
		 */
		private String minConfigRole = "ROLE_ADMIN";
		/**
		 * Minimum role for downloading backups.
		 * Backups may contain private data or private SSH keys, so they are extremely sensitive.
		 */
		private String minReadBackupsRole = "ROLE_ADMIN";
		/**
		 * Default role given to every user.
		 */
		private String defaultRole = "ROLE_ANONYMOUS";
		/**
		 * Default user tag given to every logged out user.
		 */
		private String defaultUser = "";
		/**
		 * Default read access tags for all users.
		 */
		private List<String> defaultReadAccess;
		/**
		 * Default write access tags for all users.
		 */
		private List<String> defaultWriteAccess;
		/**
		 * Default tag read access tags for all users.
		 */
		private List<String> defaultTagReadAccess;
		/**
		 * Default tag write access tags for all users.
		 */
		private List<String> defaultTagWriteAccess;
		/**
		 * Maximum HTTP requests per origin every maxRequestsPeriod. Default 50.
		 */
		private int maxRequests = 50;
		/**
		 * Refresh period for the per origin maxRequests rate limit. Default 500 nanoseconds (effectively unlimited).
		 */
		private Duration maxRequestsPeriod = ofNanos(500);
		/**
		 * Maximum concurrent HTTP requests per origin. Requests over the limit get 429.
		 * Default 0 (unlimited, only the server maxConcurrentRequests applies).
		 */
		private int maxConcurrentRequests = 0;
		/**
		 * Maximum concurrent script executions per origin. Default 5.
		 */
		private int maxConcurrentScripts = 5;
		/**
		 * Per-origin script execution limits. Map of origin selector patterns (origin, or tag+origin) to max concurrent value.
		 * No origin wildcards.
		 * Example: {"@myorg": 20, "+plugin/delta@myorg": 15, "_plugin/delta": 5}
		 * If more than one matches, the smallest limit is chosen.
		 */
		private Map<String, Integer> scriptLimits = Map.of();
		@JsonIgnore
		private Map<QualifiedTag, Integer> _scriptLimitsParsed = null;
		@JsonIgnore
		public Map<QualifiedTag, Integer> scriptLimitsParsed() {
			if (scriptLimits == null) return null;
			if (_scriptLimitsParsed == null) _scriptLimitsParsed = scriptLimits.entrySet().stream().collect(toMap(e -> tagOriginSelector(e.getKey()), Map.Entry::getValue));
			return _scriptLimitsParsed;
		}
		@JsonIgnore
		public Integer scriptLimit(String plugin) {
			if (scriptLimitsParsed() == null) return maxConcurrentScripts;
			return min(maxConcurrentScripts, scriptLimitsParsed().entrySet().stream()
				.filter(e -> e.getKey().captures(tagOriginSelector(plugin + e.getKey().origin)))
				.min(comparingInt(Map.Entry::getValue))
				.map(Map.Entry::getValue)
				.orElse(maxConcurrentScripts));
		}
		@JsonIgnore
		public Integer scriptLimit(String plugin, String origin) {
			if (scriptLimitsParsed() == null) return maxConcurrentScripts;
			return min(maxConcurrentScripts, scriptLimitsParsed().entrySet().stream()
				.filter(e -> e.getKey().captures(tagOriginSelector(plugin + origin)))
				.min(comparingInt(Map.Entry::getValue))
				.map(Map.Entry::getValue)
				.orElse(maxConcurrentScripts));
		}

		@JsonIgnore
		public boolean saml() {
			return "saml".equals(mode);
		}

		/**
		 * Claim names of the current mode: SAML attributes or JWT claims.
		 */
		@JsonIgnore
		public String usernameClaim() {
			return saml() ? samlUsername : usernameClaim;
		}

		@JsonIgnore
		public String authoritiesClaim() {
			return saml() ? samlAuthorities : authoritiesClaim;
		}

		@JsonIgnore
		public String readAccessClaim() {
			return saml() ? samlReadAccess : readAccessClaim;
		}

		@JsonIgnore
		public String writeAccessClaim() {
			return saml() ? samlWriteAccess : writeAccessClaim;
		}

		@JsonIgnore
		public String tagReadAccessClaim() {
			return saml() ? samlTagReadAccess : tagReadAccessClaim;
		}

		@JsonIgnore
		public String tagWriteAccessClaim() {
			return saml() ? samlTagWriteAccess : tagWriteAccessClaim;
		}

		@JsonIgnore
		public byte[] getSecretBytes() {
			if (isNotBlank(secret)) return secret.getBytes();
			return Base64.getDecoder().decode(base64Secret);
		}

		public SecurityConfig wrap(Props props) {
			var wrapped = this;
			var security = props.getOverride().getSecurity();
			if (isNotBlank(security.getMode())) wrapped = wrapped.withMode(security.getMode());
			if (isNotBlank(security.getClientId())) wrapped = wrapped.withClientId(security.getClientId());
			if (isNotBlank(security.getSecret()) || isNotBlank(security.getBase64Secret())) {
				wrapped = wrapped.withBase64Secret(security.getBase64Secret());
				wrapped = wrapped.withSecret(security.getSecret());
			}
			if (isNotBlank(security.getJwksUri())) wrapped = wrapped.withJwksUri(security.getJwksUri());
			if (isNotBlank(security.getSamlCertificate())) wrapped = wrapped.withSamlCertificate(security.getSamlCertificate());
			if (isNotBlank(security.getSamlAudience())) wrapped = wrapped.withSamlAudience(security.getSamlAudience());
			if (isNotBlank(security.getSamlUsername())) wrapped = wrapped.withSamlUsername(security.getSamlUsername());
			if (isNotBlank(security.getSamlVerifiedEmail())) wrapped = wrapped.withSamlVerifiedEmail(security.getSamlVerifiedEmail());
			if (isNotBlank(security.getUsernameClaim())) wrapped = wrapped.withUsernameClaim(security.getUsernameClaim());
			if (!"unset".equals(security.getVerifiedEmailClaim())) wrapped = wrapped.withVerifiedEmailClaim(security.getVerifiedEmailClaim());
			if (isNotBlank(security.getDefaultUser())) wrapped = wrapped.withDefaultUser(security.getDefaultUser());
			if (isNotBlank(security.getTokenEndpoint())) wrapped = wrapped.withTokenEndpoint(security.getTokenEndpoint());
			if (isNotBlank(security.getScimEndpoint())) wrapped = wrapped.withScimEndpoint(security.getScimEndpoint());
			if (security.getMaxRequests() != null) wrapped = wrapped.withMaxRequests(security.getMaxRequests());
			if (security.getMaxRequestsPeriod() != null) wrapped = wrapped.withMaxRequestsPeriod(security.getMaxRequestsPeriod());
			if (security.getMaxConcurrentRequests() != null) wrapped = wrapped.withMaxConcurrentRequests(security.getMaxConcurrentRequests());
			if (security.getMaxConcurrentScripts() != null) wrapped = wrapped.withMaxConcurrentScripts(security.getMaxConcurrentScripts());
			return wrapped;
		}
	}
}
