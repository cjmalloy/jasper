package jasper.component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.annotation.Timed;
import jasper.component.dto.Bundle;
import jasper.component.dto.ComponentDtoMapper;
import jasper.component.dto.LambdaBundle;
import jasper.component.dto.LambdaRequest;
import jasper.component.dto.LambdaResponse;
import jasper.component.script.ScriptDefaults;
import jasper.component.vm.JavaScript;
import jasper.component.vm.Python;
import jasper.component.vm.Shell;
import jasper.domain.Ref;
import jasper.errors.ScriptException;
import jasper.errors.UntrustedScriptException;
import jasper.plugin.config.Script;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;

import static jasper.util.Logging.getMessage;
import static java.security.MessageDigest.getInstance;
import static org.apache.commons.codec.binary.Hex.encodeHexString;
import static org.apache.commons.collections4.CollectionUtils.isEmpty;
import static org.apache.commons.lang3.StringUtils.isBlank;

@Component
public class ScriptRunner {
	private static final Logger logger = LoggerFactory.getLogger(ScriptRunner.class);

	@Autowired
	ConfigCache configs;

	@Autowired
	IngestBundle ingest;

	@Autowired
	Tagger tagger;

	@Autowired
	ScriptDefaults scriptDefaults;

	@Autowired
	JavaScript jsVm;

	@Autowired
	Python pythonVm;

	@Autowired
	Shell shell;

	@Autowired
	ComponentDtoMapper mapper;

	@Autowired
	ObjectMapper objectMapper;

	@Autowired
	@Qualifier("yamlMapper")
	ObjectMapper yamlMapper;

	void validateScript(String script) throws UntrustedScriptException {
		if (isEmpty(configs.root().getScriptWhitelist())) return;
		try {
			var scriptHash = encodeHexString(getInstance("SHA-256").digest(script.getBytes(StandardCharsets.UTF_8)));
			if (!configs.root().getScriptWhitelist().contains(scriptHash)) {
				throw new UntrustedScriptException(scriptHash);
			}
		} catch (NoSuchAlgorithmException e) {
			throw new RuntimeException(e);
		}
	}

	@Timed("jasper.scripts")
	public void runScripts(Ref ref, String scriptTag) throws UntrustedScriptException {
		var config = configs.getPluginConfig(scriptTag, ref.getOrigin(), Script.class)
			.orElse(null);
		runScripts(ref, scriptTag, config);
	}

	void runScripts(Ref ref, String scriptTag, Script config) throws UntrustedScriptException {
		if (config == null || isBlank(config.getScript())) {
			scriptDefaults.runScript(ref, scriptTag);
			return;
		}
		validateScript(config.getScript());
		logger.info("{} Running script {} on {} ({})", ref.getOrigin(), scriptTag, ref.getTitle(), ref.getUrl());
		String input;
		try {
			input = parseData(mapper.domainToDto(ref), config);
		} catch (Exception e) {
			logger.error("{} Error serializing script {} input", ref.getOrigin(), scriptTag, e);
			tagger.attachError(ref.getUrl(), ref.getOrigin(), "Error serializing script " + scriptTag + " input");
			return;
		}
		String output;
		try {
			output = runScripts(input, config);
		} catch (ScriptException e) {
			logger.error("{} Error running script {} on {} ({}): {}", ref.getOrigin(), scriptTag, ref.getTitle(), ref.getUrl(), getMessage(e));
			tagger.attachError(ref.getUrl(), ref.getOrigin(), getMessage(e), e.getLogs());
			return;
		} catch (Exception e) {
			logger.error("{} Error running script {} on {} ({}): {}", ref.getOrigin(), scriptTag, ref.getTitle(), ref.getUrl(), getMessage(e));
			tagger.attachError(ref.getUrl(), ref.getOrigin(), getMessage(e));
			return;
		}
		if (isBlank(output)) return;
		Bundle bundle;
		try {
			bundle = writeBundle(output, config, Bundle.class);
		} catch (Exception e) {
			logger.error("{} Error parsing script {} return value", ref.getOrigin(), scriptTag, e);
			tagger.attachError(ref.getUrl(), ref.getOrigin(), "Error parsing script " + scriptTag + " output", output);
			return;
		}
		ingest.createOrUpdate(bundle, ref.getOrigin(), ref.getUrl());
	}

	@Timed("jasper.scripts")
	public LambdaResponse runLambda(String origin, String tag, Script config, LambdaRequest request) throws UntrustedScriptException, ScriptException {
		if (config == null || isBlank(config.getScript())) {
			return scriptDefaults.runLambda(tag, request);
		}
		validateScript(config.getScript());
		logger.info("{} Running script {}", origin, tag);
		var url = "tag:/" + tag;
		String input;
		try {
			input = parseData(request, config);
		} catch (JsonProcessingException e) {
			logger.error("{} Error serializing script {} input", origin, tag, e);
			throw new ScriptException("Error serializing script " + tag + " input", null);
		}
		String output;
		try {
			output = runScripts(input, config);
		} catch (ScriptException e) {
			logger.error("{} Error running script {}: {}", origin, tag, getMessage(e));
			tagger.attachError(url, origin, getMessage(e), e.getLogs());
			throw e;
		} catch (Exception e) {
			logger.error("{} Error running script {}: {}", origin, tag, getMessage(e));
			tagger.attachError(url, origin, getMessage(e));
			throw new ScriptException(getMessage(e), null);
		}
		if (isBlank(output)) return null;
		LambdaBundle bundle;
		try {
			bundle = writeBundle(output, config, LambdaBundle.class);
		} catch (Exception e) {
			logger.error("{} Error parsing script {} return value", origin, tag, e);
			tagger.attachError(url, origin, "Error parsing script " + tag + " output", output);
			throw new ScriptException("Error parsing script output", null);
		}
		ingest.createOrUpdate(bundle, origin, url);
		return bundle.getResponse();
	}

	String runScripts(String input, Script config) throws ScriptException, IOException, NoSuchAlgorithmException {
		return switch (config.getLanguage().toLowerCase()) {
			case "javascript" -> jsVm.runJavaScript(config.getScript(), input, config.getTimeoutMs());
			case "python" -> pythonVm.runPython(config.getRequirements(), config.getScript(), input, config.getTimeoutMs());
			case "shell" -> shell.runShellScript(config.getScript(), input, config.getTimeoutMs());
			default -> throw new ScriptException("Script runtime not supported: " + config.getLanguage(), null);
		};
	}

	<T extends Bundle> T writeBundle(String output, Script config, Class<T> type) throws JsonProcessingException, ScriptException {
		return switch (config.getFormat().toLowerCase()) {
			case "json" -> objectMapper.readValue(output, type);
			case "yaml" -> yamlMapper.readValue(output, type);
			default -> throw new ScriptException("Script format not supported: " + config.getFormat(), null);
		};
	}

	String parseData(Object input, Script config) throws JsonProcessingException, ScriptException {
		return switch (config.getFormat().toLowerCase()) {
			case "json" -> objectMapper.writeValueAsString(input);
			case "yaml" -> yamlMapper.writeValueAsString(input);
			default -> throw new ScriptException("Script format not supported: " + config.getFormat(), null);
		};
	}
}
