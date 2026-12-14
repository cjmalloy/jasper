package jasper.component.vm;

import jasper.config.Props;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class PrespawnTest {

	Prespawn prespawn = new Prespawn();
	ProcessBuilder cat = new ProcessBuilder("cat");

	@BeforeEach
	void init() {
		prespawn.props = new Props();
		prespawn.props.setPrespawn(3);
	}

	@AfterEach
	void close() {
		prespawn.close();
	}

	void awaitIdle(int count) throws InterruptedException {
		for (var i = 0; i < 100 && prespawn.idle(cat) < count; i++) Thread.sleep(50);
		assertThat(prespawn.idle(cat)).isEqualTo(count);
	}

	String run(Process process) throws IOException {
		try (var stdin = process.getOutputStream()) {
			stdin.write("hi".getBytes(UTF_8));
		}
		return new String(process.getInputStream().readAllBytes(), UTF_8);
	}

	@Test
	void testFillsOnFirstUse() throws Exception {
		assertThat(prespawn.idle(cat)).isZero();

		assertThat(run(prespawn.start(cat))).isEqualTo("hi");

		awaitIdle(3);
	}

	@Test
	void testTakesIdleProcessAndRefills() throws Exception {
		prespawn.start(cat).destroy();
		awaitIdle(3);
		Thread.sleep(100);

		var before = Instant.now();
		var process = prespawn.start(cat);

		assertThat(process.info().startInstant()).hasValueSatisfying(start -> assertThat(start).isBefore(before));
		assertThat(run(process)).isEqualTo("hi");
		awaitIdle(3);
	}

	@Test
	void testDisabled() throws Exception {
		prespawn.props.setPrespawn(0);

		assertThat(run(prespawn.start(cat))).isEqualTo("hi");

		Thread.sleep(200);
		assertThat(prespawn.idle(cat)).isZero();
	}

	@Test
	void testCloseDestroysIdle() throws Exception {
		prespawn.start(cat).destroy();
		awaitIdle(3);

		prespawn.close();

		assertThat(prespawn.idle(cat)).isZero();
		assertThat(run(prespawn.start(cat))).isEqualTo("hi");
		Thread.sleep(200);
		assertThat(prespawn.idle(cat)).isZero();
	}
}
