package jasper.component.vm;

import jakarta.annotation.PreDestroy;
import jasper.config.Props;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps idle interpreters running and waiting on stdin, so scripts skip process startup.
 * Each process runs a single script and is never reused.
 */
@Component
public class Prespawn {
	private static final Logger logger = LoggerFactory.getLogger(Prespawn.class);

	@Autowired
	Props props;

	private final Map<String, Pool> pools = new ConcurrentHashMap<>();
	private volatile boolean closed;

	/**
	 * Take an idle process started with the same command, or start one if none are ready.
	 * Pools are filled on first use, up to {@link Props#getPrespawn()} idle processes per command.
	 */
	public Process start(ProcessBuilder builder) throws IOException {
		if (closed || props.getPrespawn() <= 0) return builder.start();
		return pools.computeIfAbsent(String.join("\0", builder.command()), k -> new Pool(builder)).take();
	}

	int idle(ProcessBuilder builder) {
		var pool = pools.get(String.join("\0", builder.command()));
		return pool == null ? 0 : pool.idle.size();
	}

	@PreDestroy
	public void close() {
		closed = true;
		pools.values().forEach(Pool::close);
	}

	private class Pool {
		final ProcessBuilder builder;
		final ConcurrentLinkedQueue<Process> idle = new ConcurrentLinkedQueue<>();
		final AtomicBoolean filling = new AtomicBoolean();

		Pool(ProcessBuilder builder) {
			this.builder = builder;
		}

		Process take() throws IOException {
			Process process;
			while ((process = idle.poll()) != null) {
				if (process.isAlive()) break;
			}
			fill();
			return process != null ? process : builder.start();
		}

		void fill() {
			if (closed || !filling.compareAndSet(false, true)) return;
			Thread.ofVirtual().start(() -> {
				try {
					while (!closed && idle.size() < props.getPrespawn()) {
						var process = builder.start();
						idle.add(process);
						if (closed) close();
					}
				} catch (IOException e) {
					logger.warn("Could not prespawn {}: {}", builder.command().getFirst(), e.getMessage());
					return;
				} finally {
					filling.set(false);
				}
				// A take may have skipped filling while this thread was finishing
				if (!closed && idle.size() < props.getPrespawn()) fill();
			});
		}

		void close() {
			Process process;
			while ((process = idle.poll()) != null) process.destroy();
		}
	}
}
