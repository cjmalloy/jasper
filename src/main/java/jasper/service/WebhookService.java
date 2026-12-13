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
import jasper.errors.NotFoundException;
import jasper.errors.ScriptException;
import jasper.errors.UntrustedScriptException;
import jasper.plugin.config.Script;
import jasper.plugin.config.Webhook;
import jasper.security.Auth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.MessageDigest;
import java.util.Base64;

import static jasper.service.FnService.config;
import static jasper.service.FnService.template;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.commons.codec.binary.Hex.encodeHexString;
import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.isNotBlank;

@Profile("webhook")
@Service
public class WebhookService {
	private static final Logger logger = LoggerFactory.getLogger(WebhookService.class);

	@Autowired
	ConfigCache configs;

	@Autowired
	Auth auth;

	@Autowired
	ScriptExecutorFactory scriptExecutorFactory;

	@Autowired
	ScriptRunner scriptRunner;

	@Autowired
	ObjectMapper objectMapper;

	/**
	 * Authenticate the request with the _webhook/{tag} or webhook/{tag} Template and run its script.
	 */
	@Bulkhead(name = "script")
	@Timed(value = "jasper.service", extraTags = {"service", "webhook"}, histogram = true)
	public LambdaResponse run(String tag, LambdaRequest request, byte[] body) throws UntrustedScriptException, ScriptException {
		var origin = auth.getOrigin();
		var template = template(configs, "webhook", tag, origin)
			.orElseThrow(() -> new NotFoundException("Webhook " + tag + origin));
		if (!configs.root().script(template.getTag(), origin)) throw new AccessDeniedException("Webhook " + tag + origin);
		var webhook = config(objectMapper, template, Webhook.class);
		if (!template.getTag().startsWith("_") && isNotBlank(webhook.getSecret())) {
			logger.error("{} Webhook {} secret is in a public Template", origin, tag);
			throw new AccessDeniedException("Webhook " + tag + origin);
		}
		var mode = webhook.getAuth();
		boolean useRole = isNotBlank(webhook.getRole()) || (mode != null && mode.isArray());
		if (useRole && !auth.canRunTemplateConfig(template.getConfig())) throw new AccessDeniedException("Webhook " + tag + origin);
		if (!authenticate(webhook, request, body, useRole)) {
			logger.warn("{} Webhook {} authentication failed", origin, tag);
			throw new AccessDeniedException("Webhook " + tag + origin);
		}
		var script = config(objectMapper, template, Script.class);
		if (isBlank(script.getScript())) throw new NotFoundException("Webhook " + tag + origin);
		var context = useRole ? FnService.requestContext(auth) : new RequestContext(origin, null, null);
		return scriptExecutorFactory.call(template.getTag(), origin, () -> scriptRunner.runLambda(origin, template.getTag(), script, request.with(webhook.getHeaders(), context)))
			.getResponse();
	}

	private static boolean authenticate(Webhook webhook, LambdaRequest request, byte[] body, boolean roleAuthorized) {
		var mode = webhook.getAuth();
		if (mode != null && !mode.isTextual() && !mode.isArray()) return false;
		if (roleAuthorized && (mode == null || mode.isArray()) && webhook.getSecret() == null) return true;
		var auth = mode == null || isBlank(mode.asText()) ? "token" : mode.asText();
		if (auth.equals("none")) return isBlank(webhook.getSecret());
		if (isBlank(webhook.getSecret())) return false;
		var prefix = webhook.getPrefix() != null ? webhook.getPrefix() : auth.equals("token") ? "Bearer " : "";
		var header = request.header(isNotBlank(webhook.getHeader()) ? webhook.getHeader() : auth.equals("token") ? "Authorization" : "X-Signature");
		if (header == null || !header.startsWith(prefix)) return false;
		var value = header.substring(prefix.length()).trim();
		return switch (auth) {
			case "token" -> MessageDigest.isEqual(value.getBytes(UTF_8), webhook.getSecret().getBytes(UTF_8));
			case "hmac" -> {
				try {
					var mac = Mac.getInstance(webhook.getAlgorithm());
					mac.init(new SecretKeySpec(webhook.getSecret().getBytes(UTF_8), webhook.getAlgorithm()));
					var digest = mac.doFinal(body == null ? new byte[0] : body);
					var expected = "base64".equalsIgnoreCase(webhook.getEncoding())
						? Base64.getEncoder().encodeToString(digest)
						: encodeHexString(digest);
					if (!"base64".equalsIgnoreCase(webhook.getEncoding())) value = value.toLowerCase();
					yield MessageDigest.isEqual(value.getBytes(UTF_8), expected.getBytes(UTF_8));
				} catch (Exception e) {
					logger.error("Invalid webhook HMAC config", e);
					yield false;
				}
			}
			default -> false;
		};
	}
}
