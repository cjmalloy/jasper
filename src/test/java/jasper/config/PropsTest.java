package jasper.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class PropsTest {

	Props props(String worker, String... workload) {
		var props = new Props();
		props.setWorker(worker);
		props.setWorkload(workload);
		return props;
	}

	@Test
	void testWorkerOriginUsesTrailingNumber() {
		assertThat(props("jasper2-worker-1", "@a", "@b").getWorkerOrigin()).isEqualTo("@b");
	}

	@Test
	void testWorkerOriginWithoutNumber() {
		assertThat(props("worker", "@a", "@b").getWorkerOrigin()).isEqualTo("@a");
	}

	@Test
	void testWorkerOriginOutOfRange() {
		assertThatThrownBy(() -> props("worker-2", "@a", "@b").getWorkerOrigin())
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("worker-2");
		assertThatThrownBy(() -> props("worker-99999999999", "@a").getWorkerOrigin())
			.isInstanceOf(IllegalStateException.class);
	}
}
