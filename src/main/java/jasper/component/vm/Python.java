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
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

import static jasper.component.vm.RunProcess.runProcess;
import static java.lang.System.getProperty;
import static java.nio.file.Files.createDirectories;
import static java.nio.file.Files.exists;
import static java.nio.file.Files.setAttribute;
import static java.nio.file.Files.writeString;
import static java.security.MessageDigest.getInstance;
import static java.time.Instant.now;
import static org.apache.commons.codec.binary.Hex.encodeHexString;
import static org.apache.commons.lang3.StringUtils.isNotBlank;

@Component
public class Python {
	private static final Logger logger = LoggerFactory.getLogger(Python.class);
	private static final Duration UPDATE_COOLDOWN = Duration.of(15, ChronoUnit.MINUTES);
	private static final Pattern PINNED = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]*(\\[[A-Za-z0-9._,\\s-]*])?\\s*===?\\s*[^\\s,;*<>=!~]+\\s*(;.*)?$");

	@Autowired
	Props props;

	@Value("http://localhost:${server.port}")
	String api;

	private final Map<String, Instant> lastUpdate = new HashMap<>();
	private final ConcurrentHashMap<String, ReentrantLock> venvLocks = new ConcurrentHashMap<>();

	// Read the length-prefixed script from stdin, leaving the rest of stdin as the script input
	// language=Python
	private final String pythonVmWrapperScript = """
import sys, types
size = int(sys.stdin.buffer.readline())
script = sys.stdin.buffer.read(size).decode('utf-8')
# Run in a fresh module registered as __main__ so pickle can resolve script definitions
main = types.ModuleType('__main__')
main.__builtins__ = __builtins__
sys.modules['__main__'] = main
exec(compile(script, '<script>', 'exec'), main.__dict__)
	""";

	/**
	 * Every requirement is pinned to an exact version, so upgrading would never change anything.
	 */
	static boolean pinned(String requirements) {
		return requirements.lines()
			.map(l -> l.replaceFirst("(^|\\s)#.*", "").strip())
			.filter(l -> !l.isEmpty())
			.allMatch(l -> PINNED.matcher(l).matches());
	}

	@Timed("jasper.vm")
	public String runPython(String requirements, String targetScript, String inputString, int timeoutMs) throws ScriptException, IOException, NoSuchAlgorithmException {
		var python = props.getPython();
		if (isNotBlank(requirements)) {
			var requirementsHash = encodeHexString(getInstance("SHA-256").digest(requirements.getBytes(StandardCharsets.UTF_8)));
			var tmpDir = Objects.toString(getProperty("java.io.tmpdir"), "/tmp");
			var venv = Paths.get(tmpDir).resolve(requirementsHash).toAbsolutePath();
			var requirementsFile = Paths.get(venv + "/requirements.txt");

			var lock = venvLocks.computeIfAbsent(requirementsHash, k -> new ReentrantLock());
			lock.lock();
			try {
				// Create virtual environment if it doesn't exist
				if (!exists(requirementsFile)) {
					var venvProcess = new ProcessBuilder(python, "-m", "venv", venv.toString()).start();
					runProcess(venvProcess, 60_000);
					createDirectories(venv);
					writeString(requirementsFile, requirements);
				}
				python = venv.resolve("bin/python").toString();

				var installed = venv.resolve(".installed");
				var upgrade = false;
				if (!lastUpdate.containsKey(requirementsHash) || lastUpdate.get(requirementsHash).isBefore(now().minus(UPDATE_COOLDOWN))) {
					lastUpdate.put(requirementsHash, now());
					// Mark requirements.txt as accessed to prevent deletion for 24 hours
					var now = FileTime.from(now());
					setAttribute(requirementsFile, "lastAccessTime", now);
					setAttribute(requirementsFile, "lastModifiedTime", now);
					upgrade = !pinned(requirements);
				}
				if (upgrade || !exists(installed)) {
					// Install requirements using pip
					var pip = venv.resolve("bin/pip").toString();
					var pipProcess = new ProcessBuilder(pip, "install", "--upgrade", "-r", requirementsFile.toString()).start();
					runProcess(pipProcess, 300_000);
					writeString(installed, "");
				}
			} finally {
				lock.unlock();
			}
		}
		var builder = new ProcessBuilder(python, "-c", pythonVmWrapperScript);
		builder.environment().put("JASPER_API", api);
		var scriptProcess = builder.start();
		// Feed stdin concurrently so the script can write output before consuming all input
		var writer = Thread.ofVirtual().start(() -> {
			try (var stdin = scriptProcess.getOutputStream()) {
				var script = targetScript.getBytes(StandardCharsets.UTF_8);
				stdin.write((script.length + "\n").getBytes(StandardCharsets.UTF_8));
				stdin.write(script);
				stdin.write(inputString.getBytes(StandardCharsets.UTF_8));
				stdin.flush();
			} catch (IOException e) {
				logger.warn("Script terminated before receiving input.");
			}
		});
		try {
			return runProcess(scriptProcess, timeoutMs);
		} finally {
			writer.interrupt();
		}
	}
}
