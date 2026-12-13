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
import jasper.plugin.config.Fn;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.util.List;

import static org.apache.commons.lang3.StringUtils.isBlank;

@Profile("fn")
@Service
public class FnService {

	@Autowired
	ConfigCache configs;

	@Autowired
	ScriptExecutorFactory scriptExecutorFactory;

	@Autowired
	ScriptRunner scriptRunner;

	@Bulkhead(name = "function")
	@PreAuthorize("@auth.canRunFn(#fn)")
	@Timed(value = "jasper.service", extraTags = {"service", "fn"}, histogram = true)
	public LambdaResponse run(Template fn, LambdaRequest request) throws UntrustedScriptException, ScriptException {
		if (!configs.root().script(fn.getTag(), fn.getOrigin())) throw new AccessDeniedException("Function " + fn.getTag());
		var script = configs.templateConfig(fn, Fn.class);
		if (isBlank(script.getScript())) throw new AccessDeniedException("Function " + fn.getTag() + " has no script");
		return scriptExecutorFactory.call(fn.getTag(), fn.getOrigin(), () -> scriptRunner.runLambda(fn.getOrigin(), fn.getTag(), script, request.without(List.of("authorization", "cookie"))));
	}
}
