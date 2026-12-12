package jasper.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jasper.component.ConfigCache;
import jasper.errors.NotFoundException;
import jasper.plugin.config.Fn;
import jasper.security.Auth;
import jasper.web.rest.FnController;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import static jasper.security.AuthoritiesConstants.USER;
import static jasper.service.FnService.config;
import static jasper.service.FnService.template;
import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.removeStart;

/**
 * Fixed endpoints are only enabled by their Template:
 * /api/v1/fn/{tag} and its deprecated alias /api/v1/{tag} by _fn/{tag} or fn/{tag},
 * and /api/v1/webhook/smtp by _webhook/smtp or webhook/smtp.
 */
public class FnInterceptor implements HandlerInterceptor {
	public static final String[] PATHS = {
		"/api/v1/fn/**",
		"/api/v1/scrape/**",
		"/api/v1/oembed",
		"/api/v1/oembed/**",
		"/api/v1/webhook/smtp",
	};

	private final ConfigCache configs;
	private final Auth auth;
	private final ObjectMapper objectMapper;

	public FnInterceptor(ConfigCache configs, Auth auth, ObjectMapper objectMapper) {
		this.configs = configs;
		this.auth = auth;
		this.objectMapper = objectMapper;
	}

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
		if (!(handler instanceof HandlerMethod method) || method.getBeanType() == FnController.class) return true;
		var path = removeStart(request.getRequestURI().substring(request.getContextPath().length()), "/api/v1/");
		if (path.equals("webhook/smtp")) {
			var origin = request.getParameter("origin");
			template(configs, "webhook", "smtp", isBlank(origin) ? "" : origin)
				.orElseThrow(() -> new NotFoundException("Webhook smtp"));
			return true;
		}
		var tag = removeStart(path, "fn/");
		var fn = config(objectMapper, template(configs, "fn", tag, auth.getOrigin())
			.orElseThrow(() -> new NotFoundException("Function " + tag)), Fn.class);
		if (!auth.hasRole(isBlank(fn.getRole()) ? USER : fn.getRole())) throw new AccessDeniedException("Function " + tag);
		return true;
	}
}
