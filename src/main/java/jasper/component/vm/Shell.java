package jasper.component.vm;

import io.micrometer.core.annotation.Timed;
import jasper.config.Props;
import jasper.errors.ScriptException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

import static jasper.component.vm.RunProcess.runProcess;

@Component
public class Shell {
	private static final Logger logger = LoggerFactory.getLogger(Shell.class);

	@Autowired
	Props props;

	@Autowired
	Prespawn prespawn;

	@Value("http://localhost:${server.port}")
	String api;

	// Read the NUL terminated script from stdin, leaving the rest of stdin as the script input
	// language=Bash
	private static final String WRAPPER = "IFS= read -r -d '' SCRIPT; exec \"$0\" -c \"$SCRIPT\" \"$0\"";

	@Timed("jasper.vm")
	public String runShellScript(String targetScript, String inputString, int timeoutMs) throws ScriptException, IOException {
		var builder = new ProcessBuilder(props.getShell(), "-c", WRAPPER, props.getShell());
		builder.environment().put("JASPER_API", api);
		var process = prespawn.start(builder);
		try (var writer = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8)) {
			writer.write(targetScript);
			writer.write("\0");
			writer.write(inputString);
			writer.write("\n");
			writer.flush();
		} catch (IOException e) {
			logger.warn("Script terminated before receiving input.");
		}
		return runProcess(process, timeoutMs);
	}
}
