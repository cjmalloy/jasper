package jasper.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.benmanes.caffeine.cache.Cache;
import jakarta.annotation.PostConstruct;
import jasper.component.dto.ComponentDtoMapper;
import jasper.config.Config.SecurityConfig;
import jasper.config.Config.ServerConfig;
import jasper.config.Props;
import jasper.domain.External;
import jasper.domain.Plugin;
import jasper.domain.Template;
import jasper.domain.User;
import jasper.errors.AlreadyExistsException;
import jasper.plugin.config.Index;
import jasper.repository.PluginRepository;
import jasper.repository.RefRepository;
import jasper.repository.TemplateRepository;
import jasper.repository.UserRepository;
import jasper.repository.filter.RefFilter;
import jasper.repository.spec.OriginSpec;
import jasper.service.dto.RefDto;
import jasper.service.dto.TemplateDto;
import jasper.util.Archive;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.integration.annotation.ServiceActivator;
import org.springframework.messaging.Message;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import static jasper.component.Replicator.deletedTag;
import static jasper.component.Replicator.isDeletorTag;
import static jasper.domain.User.merge;
import static jasper.domain.proj.HasOrigin.fromParts;
import static jasper.domain.proj.HasOrigin.isSubOrigin;
import static jasper.domain.proj.HasOrigin.origin;
import static jasper.domain.proj.HasOrigin.parentOrigin;
import static jasper.domain.proj.HasOrigin.parts;
import static jasper.domain.proj.HasOrigin.subOrigin;
import static jasper.domain.proj.Tag.tagOrigin;
import static jasper.plugin.Origin.getOrigin;
import static jasper.repository.spec.QualifiedTag.concat;
import static jasper.repository.spec.TagSpec.isDownwardTag;
import static jasper.repository.spec.TagSpec.isLatest;
import static jasper.util.Crypto.keyPair;
import static jasper.util.Crypto.writeSshPrivateKey;
import static jasper.util.Crypto.writeSshPublicKey;
import static java.util.Comparator.comparing;
import static java.util.Optional.empty;
import static java.util.Optional.ofNullable;
import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.isEmpty;
import static org.apache.commons.lang3.StringUtils.isNotBlank;

@Component
public class ConfigCache {
	private static final Logger logger = LoggerFactory.getLogger(ConfigCache.class);

	@Autowired
	Props props;

	@Autowired
	RefRepository refRepository;

	@Autowired
	UserRepository userRepository;

	@Autowired
	PluginRepository pluginRepository;

	@Autowired
	TemplateRepository templateRepository;

	@Autowired
	IngestTemplate ingestTemplate;

	@Autowired
	IngestUser ingestUser;

	@Autowired
	ObjectMapper objectMapper;

	@Autowired
	ComponentDtoMapper dtoMapper;

	@Autowired
	ConfigCache self;

	@Autowired
	CacheManager cacheManager;

	@Value("#{environment.matchesProfiles('archive')}")
	boolean archive;

	private static final Set<String> LOCAL_KEYS = Set.of("+user", "_config/server", "_config/index");

	Set<String> configCacheTags = ConcurrentHashMap.newKeySet();
	Set<Consumer<ServerConfig>> rootListeners = ConcurrentHashMap.newKeySet();
	Set<Consumer<String>> securityListeners = ConcurrentHashMap.newKeySet();

	@PostConstruct
	public void init() {
		if (template(concat("_config/server", props.getWorkerOrigin()), props.getLocalOrigin()).isEmpty()) {
			try {
				ingestTemplate.create(config(isBlank(props.getWorkerOrigin()) ? "Server Config" : props.getOrigin() + " Worker Server Config"));
			} catch (AlreadyExistsException e) {
				// Race to init
			}
		}
		if (template("_config/index", "").isEmpty()) {
			try {
				ingestTemplate.create(index("DB Indices"));
			} catch (AlreadyExistsException e) {
				// Race to init
			}
		}
		if (!userRepository.existsCurrent("+user" + props.getLocalOrigin())) {
			try {
				var user = new User();
				user.setTag("+user");
				user.setOrigin(props.getLocalOrigin());
				var kp = keyPair(root().getKeyType(), root().getKeySize());
				user.setKey(writeSshPrivateKey(kp));
				user.setPubKey(writeSshPublicKey(kp.getPublic(), KeyUtils.getFingerPrint(kp.getPublic())));
				ingestUser.create(user);
			} catch (Exception e) {
				// Could not generate host keys
			}
		}
	}

	@CacheEvict(value = "config-cache", allEntries = true)
	public void clearConfigCache() {
		configCacheTags.clear();
		logger.info("Cleared config cache.");
	}

	@CacheEvict(value = {
		"user-cache",
		"user-dto-cache",
		"user-dto-page-cache",
		"external-user-cache"
	}, allEntries = true)
	public void clearUserCache() {
		logger.info("Cleared user cache.");
	}

	@CacheEvict(value = {
		"plugin-cache",
		"plugin-config-cache",
		"plugin-dto-cache",
		"plugin-dto-page-cache",
	}, allEntries = true)
	public void clearPluginCache() {
		logger.debug("Cleared plugin cache.");
	}

	@CacheEvict(value = {
		"template-cache",
		"template-config-cache",
		"template-cache-wrapped",
		"template-idp-cache",
		"template-schemas-cache",
		"template-defaults-cache",
		"template-dto-cache",
		"template-dto-page-cache",
		"fn-cache",
		"webhook-cache",
	}, allEntries = true, beforeInvocation = true)
	public void clearTemplateCache() {
		securityListeners.forEach(listener -> listener.accept(""));
		logger.debug("Cleared template cache.");
	}

	public void clearUserCache(String origin) {
		evict(origin, false, "user-cache", "user-dto-cache", "external-user-cache");
		clear("user-dto-page-cache");
		logger.debug("{} Cleared user cache.", origin);
	}

	public void clearPluginCache(String origin) {
		evict(origin, false, "plugin-cache", "plugin-config-cache", "plugin-dto-cache");
		clear("plugin-dto-page-cache");
		logger.debug("{} Cleared plugin cache.", origin);
	}

	public void clearTemplateCache(String origin) {
		clearTemplateCache(origin, null);
	}

	public void clearOembedCache(String origin) {
		// Evict the providers first, otherwise the config cache cooldown could refill embeds from stale providers
		var providers = cacheManager.getCache("config-cache");
		if (providers != null) providers.evict("+plugin/oembed" + origin(origin));
		evict(origin, false, "oembed-cache");
		logger.debug("{} Cleared oEmbed cache.", origin);
	}

	/**
	 * Only notifies security listeners when the changed template may be _config/security or _config/security/* (tag is null, matches, or deletes it).
	 */
	public void clearTemplateCache(String origin, String tag) {
		evict(origin, false, "template-cache", "template-config-cache", "template-schemas-cache", "template-defaults-cache", "template-dto-cache", "fn-cache", "webhook-cache");
		// Security config is inherited by sub-origins
		evict(origin, true, "template-cache-wrapped", "template-idp-cache");
		if (tag == null || isSecurityTag(isDeletorTag(tag) ? deletedTag(tag) : tag)) securityListeners.forEach(listener -> listener.accept(origin(origin)));
		clear("template-dto-page-cache");
		logger.debug("{} Cleared template cache.", origin);
	}

	private static boolean isSecurityTag(String tag) {
		return "_config/security".equals(tag) || tag.startsWith("_config/security/");
	}

	private void clear(String name) {
		var cache = cacheManager.getCache(name);
		if (cache != null) cache.clear();
	}

	private void evict(String origin, boolean nested, String ...names) {
		var o = origin(origin);
		for (var name : names) {
			var cache = cacheManager.getCache(name);
			if (cache == null) continue;
			if (cache.getNativeCache() instanceof Cache<?, ?> c) {
				c.asMap().keySet().removeIf(key -> keyMatches(key, o, nested));
			} else {
				cache.clear();
			}
		}
	}

	/**
	 * Cache keys are either a qualified tag (tag + origin), a list starting with
	 * the origin, or one of the fixed keys for the local origin.
	 */
	private boolean keyMatches(Object key, String origin, boolean nested) {
		if (key instanceof List<?> l && !l.isEmpty() && l.getFirst() instanceof String o) return originMatches(o, origin, nested);
		if (key instanceof String s) {
			if (LOCAL_KEYS.contains(s) && originMatches(props.getLocalOrigin(), origin, nested)) return true;
			return originMatches(tagOrigin(s), origin, nested);
		}
		return true;
	}

	private boolean originMatches(String keyOrigin, String origin, boolean nested) {
		if (nested) return isSubOrigin(origin, keyOrigin);
		return origin.equals(origin(keyOrigin));
	}

	@Cacheable("user-cache")
	public User getUser(String qualifiedTag) {
		if (isEmpty(qualifiedTag)) return null;
		return merge(current(userRepository.findAllByQualifiedSuffix(qualifiedTag.substring(1)), null))
			.orElse(null);
	}

	@Cacheable(value = "external-user-cache", key = "{#origin, #externalId}")
	public Optional<User> getUserByExternalId(String origin, String externalId) {
		return merge(current(userRepository.findAllByOriginAndExternalId(origin, externalId), externalId));
	}

	/**
	 * In archive mode the users may include older versions. Replace them with the current version
	 * of each user, skipping tombstones and users whose current version no longer has the external ID.
	 */
	private List<User> current(List<User> users, String externalId) {
		if (!archive) return users;
		return users.stream()
			.map(User::getQualifiedTag)
			.distinct()
			.map(userRepository::findCurrent)
			.flatMap(Optional::stream)
			.filter(u -> externalId == null || u.getExternal() != null && u.getExternal().getIds() != null && u.getExternal().getIds().contains(externalId))
			.toList();
	}

	public User createUser(String tag, String origin, String externalId) {
		var user = new User();
		user.setTag(tag);
		user.setOrigin(origin);
		user.setExternal(External.builder()
			.ids(List.of(externalId))
			.build());
		ingestUser.create(user);
		return user;
	}

	public void setExternalId(String tag, String origin, String externalId) {
		if (!archive) {
			userRepository.setExternalId(tag, origin, externalId);
			return;
		}
		// Archive is append only, so add a new version instead of updating in place
		var user = userRepository.findCurrent(tag + origin).orElse(null);
		if (user == null || user.hasExternalId(externalId)) return;
		var ids = new ArrayList<String>();
		if (user.getExternal() != null && user.getExternal().getIds() != null) ids.addAll(user.getExternal().getIds());
		ids.add(externalId);
		user.setExternal(External.builder().ids(ids).build());
		ingestUser.update(user);
	}

	@Cacheable(value = "user-cache", key = "'+user'")
	public User user() {
		return userRepository.findCurrent("+user" + props.getLocalOrigin())
			.orElse(null);
	}

	@Cacheable(value = "config-cache", key = "#tag + #origin + '@' + #url")
	public <T> T getConfig(String url, String origin, String tag, Class<T> toValueType) {
		configCacheTags.add(tag);
		return refRepository.findOneByUrlAndOrigin(url, origin)
			.map(r -> r.getPlugin(tag, toValueType))
			.orElse(objectMapper.convertValue(objectMapper.createObjectNode(), toValueType));
	}

	@Cacheable(value = "config-cache", key = "#tag + #origin")
	public <T> List<T> getAllConfigs(String origin, String tag, Class<T> toValueType) {
		configCacheTags.add(tag);
		return refRepository.findAllCurrent(
				RefFilter.builder()
					.origin(origin)
					.query(tag).build().spec()).stream()
			.map(r -> r.getPlugin(tag, toValueType))
			.toList();
	}

	@Cacheable(value = "config-cache", key = "'+plugin/origin' + #local")
	public RefDto getRemote(String local) {
		configCacheTags.add("+plugin/origin");
		String origin = "";
		while (isNotBlank(local)) {
			var finalLocal = local;
			var remote = refRepository.findAllCurrent(
					RefFilter.builder()
						.origin(origin)
						.query("+plugin/origin").build().spec())
				.stream()
				.filter(r -> finalLocal.equals(getOrigin(r).getLocal()))
				.findFirst()
				.map(dtoMapper::domainToDto)
				.orElse(null);
			if (remote != null) return remote;
			var p = parts(local);
			origin = fromParts(origin, p[0]);
			p[0] = "";
			local = fromParts(p);
		}
		return null;
	}

	public boolean isConfigTag(String tag) {
		return configCacheTags.contains(tag);
	}

	@Cacheable(value = "plugin-config-cache", key = "#tag + #origin")
	public <T> Optional<T> getPluginConfig(String tag, String origin, Class<T> toValueType) {
		if (!pluginRepository.existsCurrent(tag + origin)) return empty();
		return plugin(tag, origin)
			.map(Plugin::getConfig)
			.map(n -> objectMapper.convertValue(n, toValueType))
			.or(() -> ofNullable(objectMapper.convertValue(objectMapper.createObjectNode(), toValueType)));
	}

	@Cacheable(value = "plugin-cache", key = "#tag + #origin")
	public Optional<Plugin> getPlugin(String tag, String origin) {
		return plugin(tag, origin);
	}

	private Optional<Plugin> plugin(String tag, String origin) {
		return pluginRepository.findByTagAndOrigin(tag, origin);
	}

	@Cacheable(value = "template-config-cache", key = "#template + #origin")
	public <T> Optional<T> getTemplateConfig(String template, String origin, Class<T> toValueType) {
		return template(template, origin)
			.map(Template::getConfig)
			.map(n -> objectMapper.convertValue(n, toValueType));
	}

	@Cacheable(value = "template-cache", key = "#template + #origin")
	public Optional<Template> getTemplate(String template, String origin) {
		return template(template, origin);
	}

	private Optional<Template> template(String template, String origin) {
		return templateRepository.findByTemplateAndOrigin(template, origin);
	}

	/**
	 * The private _fn/{tag} Template, or the public fn/{tag} Template.
	 * A blank tag selects the bare _fn or fn Template.
	 */
	@Cacheable(value = "fn-cache", key = "{#origin, #tag ?: ''}")
	public Template getFn(String tag, String origin) {
		return getPrefixedTemplate(tag, origin);
	}

	/**
	 * The private _webhook/{tag} Template, or the public webhook/{tag} Template.
	 * A blank tag selects the bare _webhook or webhook Template.
	 */
	@Cacheable(value = "webhook-cache", key = "{#origin, #tag ?: ''}")
	public Template getWebhook(String tag, String origin) {
		return getPrefixedTemplate(tag, origin);
	}

	private Template getPrefixedTemplate(String tag, String origin) {
		return templateRepository.findByTemplateAndOrigin("_" + tag, origin)
			.or(() -> templateRepository.findByTemplateAndOrigin(tag, origin))
			.orElse(null);
	}

	/**
	 * Convert a Template config to the given type, using defaults for a missing config.
	 */
	public <T> T templateConfig(Template template, Class<T> toValueType) {
		return objectMapper.convertValue(template.getConfig() == null ? objectMapper.createObjectNode() : template.getConfig(), toValueType);
	}

	@Cacheable(value = "template-cache", key = "'_config/server'")
	public ServerConfig root() {
		return getTemplateConfig(concat("_config/server", props.getWorkerOrigin()), props.getLocalOrigin(), ServerConfig.class)
			.or(() -> getTemplateConfig("_config/server", props.getLocalOrigin(), ServerConfig.class))
			.orElse(ServerConfig.builderFor(props.getOrigin()).build())
			.wrap(props);
	}

	public void rootUpdate(Consumer<ServerConfig> listener) {
		listener.accept(self.root());
		rootListeners.add(listener);
	}

	/**
	 * Called with an origin whose security settings, and those of its sub-origins, may have changed.
	 */
	public void securityUpdate(Consumer<String> listener) {
		securityListeners.add(listener);
	}

	@ServiceActivator(inputChannel = "templateRxChannel")
	public void handleTemplateUpdate(Message<TemplateDto> message) {
		var template = message.getPayload();
		if (isBlank(template.getTag())) return;
		if (!origin(props.getLocalOrigin()).equals(origin(template.getOrigin()))) return;
		// Delete notices are tagged with the deletor tag
		var tag = isDeletorTag(template.getTag()) ? deletedTag(template.getTag()) : template.getTag();
		if (concat("_config/server", props.getWorkerOrigin()).equals(tag)) {
			logger.debug("Server config template updated, updating listeners");
			rootListeners.forEach(listener -> listener.accept(self.root()));
		}
	}

	@Cacheable(value = "template-cache", key = "'_config/index'")
	public Index index() {
		return getTemplateConfig(concat("_config/index", props.getWorkerOrigin()), props.getLocalOrigin(), Index.class)
			.or(() -> getTemplateConfig("_config/index", props.getLocalOrigin(), Index.class))
			.orElse(Index.builder().build());
	}

	@Cacheable(value = "template-cache-wrapped", key = "'_config/security' + #origin")
	public SecurityConfig security(String origin) {
		return securityTemplates(origin).stream()
			.filter(t -> "_config/security".equals(t.getTag()))
			.findFirst()
			.map(t -> templateConfig(t, SecurityConfig.class))
			.orElseGet(SecurityConfig::new)
			.wrap(props);
	}

	/**
	 * Additional identity providers from the _config/security/* templates of the nearest origin with security configs.
	 * Each one is a complete, independent config: nothing is inherited from _config/security.
	 * Identity providers without a mode are skipped.
	 */
	@Cacheable(value = "template-idp-cache", key = "'_config/security/' + #origin")
	public List<SecurityConfig> identityProviders(String origin) {
		var result = new ArrayList<SecurityConfig>();
		for (var t : securityTemplates(origin)) {
			if ("_config/security".equals(t.getTag())) continue;
			try {
				var idp = templateConfig(t, SecurityConfig.class).withIdp(t.getTag());
				if (isNotBlank(idp.getMode())) result.add(idp);
			} catch (IllegalArgumentException e) {
				logger.error("{} Invalid identity provider {}", origin, t.getTag(), e);
			}
		}
		return List.copyOf(result);
	}

	/**
	 * The _config/security and _config/security/* templates of the nearest origin with any of them, sorted by tag.
	 * Parent origins are only a fallback when an origin has no security configs at all.
	 */
	private List<Template> securityTemplates(String origin) {
		do {
			var spec = OriginSpec.<Template>isOrigin(origin).and(isDownwardTag("_config/security"));
			// In archive mode only the latest version counts, and a blank version is a tombstone
			if (archive) spec = spec.and(isLatest());
			var templates = templateRepository.findAll(spec).stream()
				.filter(t -> isSecurityTag(t.getTag()) && !isDeletorTag(t.getTag()))
				.filter(t -> !archive || !Archive.isBlank(t))
				.filter(t -> t.getConfig() == null || !t.getConfig().path("disabled").asBoolean())
				.sorted(comparing(Template::getTag))
				.toList();
			if (!templates.isEmpty()) return templates;
			origin = parentOrigin(origin);
		} while (isNotBlank(origin));
		return List.of();
	}

	@Cacheable(value = "template-schemas-cache", key = "#tag + #origin")
	public List<TemplateDto> getSchemas(String tag, String origin) {
		return templateRepository.findAllForTagAndOriginWithSchema(tag, origin)
			.stream()
			// In archive mode a blank version is a tombstone
			.filter(t -> !archive || !Archive.isBlank(t))
			.map(dtoMapper::domainToDto)
			.toList();
	}

	@Cacheable(value = "template-defaults-cache", key = "#tag + #origin")
	public List<TemplateDto> getDefaults(String tag, String origin) {
		return templateRepository.findAllForTagAndOriginWithDefaults(tag, origin)
			.stream()
			// In archive mode a blank version is a tombstone
			.filter(t -> !archive || !Archive.isBlank(t))
			.map(dtoMapper::domainToDto)
			.toList();
	}

	private Template config(String name) {
		var config = ServerConfig.builderFor(subOrigin(props.getLocalOrigin(), props.getWorkerOrigin())).build();
		var template = new Template();
		template.setOrigin(props.getLocalOrigin());
		template.setTag(concat("_config/server", props.getWorkerOrigin()));
		template.setName(name);
		template.setConfig(objectMapper.convertValue(config, ObjectNode.class));
		return template;
	}

	private Template index(String name) {
		var config = Index.builder().build();
		var template = new Template();
		template.setOrigin("");
		template.setTag("_config/index");
		template.setName(name);
		template.setConfig(objectMapper.convertValue(config, ObjectNode.class));
		return template;
	}
}
