package jasper.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import io.micrometer.core.annotation.Timed;
import jasper.component.ConfigCache;
import jasper.component.Ingest;
import jasper.component.ScriptExecutorFactory;
import jasper.component.ScriptRunner;
import jasper.component.dto.LambdaRequest;
import jasper.component.dto.LambdaRequest.RequestContext;
import jasper.component.dto.LambdaResponse;
import jasper.domain.Ref;
import jasper.errors.NotFoundException;
import jasper.errors.ScriptException;
import jasper.errors.UntrustedScriptException;
import jasper.plugin.config.Script;
import jasper.plugin.config.Webhook;
import jasper.service.dto.SmtpWebhookDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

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
	ScriptExecutorFactory scriptExecutorFactory;

	@Autowired
	ScriptRunner scriptRunner;

	@Autowired
	Ingest ingest;

	@Autowired
	SmtpService smtpService;

	@Autowired
	ObjectMapper objectMapper;

	/**
	 * Fixed endpoints are only enabled by their _webhook/{tag} or webhook/{tag} Template.
	 */
	public void check(String origin, String tag) {
		template(configs, "webhook", tag, origin).orElseThrow(() -> new NotFoundException("Webhook " + tag + origin));
	}

	/**
	 * Authenticate the request with the _webhook/{tag} or webhook/{tag} Template and run its script.
	 * Without a script, the built-in default for the tag runs.
	 */
	@Bulkhead(name = "script")
	@Timed(value = "jasper.service", extraTags = {"service", "webhook"}, histogram = true)
	public LambdaResponse run(String origin, String tag, LambdaRequest request, byte[] body) throws UntrustedScriptException, ScriptException {
		if (!configs.root().web(origin)) throw new AccessDeniedException("Webhook " + tag + origin);
		var template = template(configs, "webhook", tag, origin)
			.orElseThrow(() -> new NotFoundException("Webhook " + tag + origin));
		if (!configs.root().script(template.getTag(), origin)) throw new AccessDeniedException("Webhook " + tag + origin);
		var webhook = config(objectMapper, template, Webhook.class);
		if (!template.getTag().startsWith("_") && isNotBlank(webhook.getSecret())) {
			logger.error("{} Webhook {} secret is in a public Template", origin, tag);
			throw new AccessDeniedException("Webhook " + tag + origin);
		}
		if (!authenticate(webhook, request, body)) {
			logger.warn("{} Webhook {} authentication failed", origin, tag);
			throw new AccessDeniedException("Webhook " + tag + origin);
		}
		var script = config(objectMapper, template, Script.class);
		if (isBlank(script.getScript())) return runDefault(origin, tag, request);
		return scriptExecutorFactory.call(template.getTag(), origin, () -> scriptRunner.runLambda(origin, template.getTag(), script, request.with(webhook.getHeaders(), new RequestContext(origin, null, null))))
			.getResponse();
	}

	private LambdaResponse runDefault(String origin, String tag, LambdaRequest request) {
		switch (tag) {
			case "smtp":
				Ref ref;
				try {
					var email = objectMapper.readValue(request.isBase64Encoded()
						? Base64.getDecoder().decode(request.body())
						: request.body().getBytes(UTF_8), SmtpWebhookDto.class);
					ref = smtpService.toRef(email, origin);
				} catch (DataAccessException | TransactionException e) {
					throw e;
				} catch (Exception e) {
					logger.warn("{} Invalid email webhook: {}", origin, e.getMessage());
					return new LambdaResponse(400, null, null, false);
				}
				ingest.create(origin, ref);
				return null;
		}
		throw new NotFoundException("Webhook " + tag + origin);
	}

	static boolean authenticate(Webhook webhook, LambdaRequest request, byte[] body) {
		var auth = isBlank(webhook.getAuth()) ? "token" : webhook.getAuth();
		if (auth.equals("none")) return true;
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
