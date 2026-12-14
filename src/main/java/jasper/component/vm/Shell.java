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

	@Value("http://localhost:${server.port}")
	String api;

	// language=Sh
	private final String wrapperScript = """
IFS= read -r -d '' JASPER_SCRIPT
eval "unset JASPER_SCRIPT
$JASPER_SCRIPT"
""";

	@Timed("jasper.vm")
	public String runShellScript(String targetScript, String inputString, int timeoutMs) throws ScriptException, IOException {
		// Read the script from stdin since a single argument is limited to 128 KiB
		var builder = new ProcessBuilder(props.getShell(), "-c", wrapperScript, props.getShell());
		builder.environment().put("JASPER_API", api);
		var process = builder.start();
		// Feed stdin concurrently so a script that writes before reading cannot deadlock or escape the timeout
		var inputThread = Thread.ofVirtual().start(() -> {
			try (var writer = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8)) {
				writer.write(targetScript);
				writer.write("\0"); // null character as delimiter
				writer.write(inputString);
				writer.write("\n");
				writer.flush();
			} catch (IOException e) {
				logger.warn("Script terminated before receiving input.");
			}
		});
		try {
			return runProcess(process, timeoutMs);
		} finally {
			// The process has been destroyed, so a blocked write fails with a broken pipe
			try {
				inputThread.join(5_000);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
	}
}
