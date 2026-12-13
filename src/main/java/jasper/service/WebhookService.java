package jasper.service;

import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import io.micrometer.core.annotation.Timed;
import jasper.component.ConfigCache;
import jasper.component.ScriptExecutorFactory;
import jasper.component.ScriptRunner;
import jasper.component.dto.LambdaRequest;
import jasper.component.dto.LambdaResponse;
import jasper.domain.Template;
import jasper.errors.ScriptException;
import jasper.errors.UntrustedScriptException;
import jasper.plugin.config.Webhook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import static org.apache.commons.lang3.StringUtils.isBlank;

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

	@Bulkhead(name = "script")
	@PreAuthorize("@auth.canRunWebhook(#webhook, #request, #body)")
	@Timed(value = "jasper.service", extraTags = {"service", "webhook"}, histogram = true)
	public LambdaResponse run(Template webhook, LambdaRequest request, byte[] body) throws UntrustedScriptException, ScriptException {
		if (!configs.root().script(webhook.getTag(), webhook.getOrigin())) throw new AccessDeniedException("Webhook " + webhook.getTag() + webhook.getOrigin());
		var script = configs.templateConfig(webhook, Webhook.class);
		if (isBlank(script.getScript())) throw new AccessDeniedException("Webhook " + webhook.getTag() + webhook.getOrigin() + " has no script");
		return scriptExecutorFactory.call(webhook.getTag(), webhook.getOrigin(), () -> scriptRunner.runLambda(webhook.getOrigin(), webhook.getTag(), script, request))
			.getResponse();
	}
}
