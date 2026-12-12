package jasper.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import io.micrometer.core.annotation.Timed;
import jasper.component.ConfigCache;
import jasper.component.ScriptExecutorFactory;
import jasper.component.ScriptRunner;
import jasper.component.dto.LambdaRequest;
import jasper.component.dto.LambdaRequest.RequestContext;
import jasper.component.dto.LambdaResponse;
import jasper.domain.Template;
import jasper.errors.NotFoundException;
import jasper.errors.ScriptException;
import jasper.errors.UntrustedScriptException;
import jasper.plugin.config.Fn;
import jasper.plugin.config.Script;
import jasper.security.Auth;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

import static jasper.security.AuthoritiesConstants.ADMIN;
import static jasper.security.AuthoritiesConstants.EDITOR;
import static jasper.security.AuthoritiesConstants.MOD;
import static jasper.security.AuthoritiesConstants.USER;
import static jasper.security.AuthoritiesConstants.VIEWER;
import static org.apache.commons.lang3.StringUtils.isBlank;

@Service
public class FnService {
	static final String TAG_REGEX = "[a-z0-9]+(?:[./][a-z0-9]+)*";

	@Autowired
	Auth auth;

	@Autowired
	ConfigCache configs;

	@Autowired
	ScriptExecutorFactory scriptExecutorFactory;

	@Autowired
	ScriptRunner scriptRunner;

	@Autowired
	ObjectMapper objectMapper;

	/**
	 * Run the script in the _fn/{tag} or fn/{tag} Template.
	 */
	@Bulkhead(name = "script")
	@Timed(value = "jasper.service", extraTags = {"service", "fn"}, histogram = true)
	public LambdaResponse run(String tag, LambdaRequest request) throws UntrustedScriptException, ScriptException {
		var template = template(configs, "fn", tag, auth.getOrigin())
			.orElseThrow(() -> new NotFoundException("Function " + tag));
		if (!configs.root().script(template.getTag(), auth.getOrigin())) throw new AccessDeniedException("Function " + tag);
		var fn = config(objectMapper, template, Fn.class);
		if (!auth.hasRole(isBlank(fn.getRole()) ? USER : fn.getRole())) throw new AccessDeniedException("Function " + tag);
		var script = config(objectMapper, template, Script.class);
		if (isBlank(script.getScript())) throw new NotFoundException("Function " + tag);
		var user = auth.getUserTag();
		var context = new RequestContext(auth.getOrigin(), user == null ? null : user.toString(), role());
		return scriptExecutorFactory.call(template.getTag(), auth.getOrigin(), () -> scriptRunner.runLambda(auth.getOrigin(), template.getTag(), script, request.with(fn.getHeaders(), context)))
			.getResponse();
	}

	/**
	 * Fixed endpoints are only enabled by their _fn/{tag} or fn/{tag} Template, and check its role.
	 */
	public void check(String tag) {
		check("fn", tag, auth.getOrigin());
	}

	/**
	 * Fixed endpoints are only enabled by their _{prefix}/{tag} or {prefix}/{tag} Template, and check its role.
	 */
	public void check(String prefix, String tag, String origin) {
		var fn = config(objectMapper, template(configs, prefix, tag, origin)
			.orElseThrow(() -> new NotFoundException(prefix + "/" + tag + origin)), Fn.class);
		if (!auth.hasRole(isBlank(fn.getRole()) ? USER : fn.getRole())) throw new AccessDeniedException(prefix + "/" + tag + origin);
	}

	private String role() {
		for (var role : List.of(ADMIN, MOD, EDITOR, USER, VIEWER)) {
			if (auth.hasRole(role)) return role;
		}
		return null;
	}

	/**
	 * The private _{prefix}/{tag} Template, or the public {prefix}/{tag} Template.
	 * A blank tag selects the bare _{prefix} or {prefix} Template.
	 */
	static Optional<Template> template(ConfigCache configs, String prefix, String tag, String origin) {
		if (isBlank(tag)) return configs.getTemplate("_" + prefix, origin)
			.or(() -> configs.getTemplate(prefix, origin));
		if (!tag.matches(TAG_REGEX)) return Optional.empty();
		return configs.getTemplate("_" + prefix + "/" + tag, origin)
			.or(() -> configs.getTemplate(prefix + "/" + tag, origin));
	}

	static <T> T config(ObjectMapper objectMapper, Template template, Class<T> type) {
		return objectMapper.convertValue(template.getConfig() == null ? objectMapper.createObjectNode() : template.getConfig(), type);
	}
}
