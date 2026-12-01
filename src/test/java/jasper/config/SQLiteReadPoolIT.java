package jasper.config;

import jakarta.persistence.EntityManager;
import jasper.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks read-only JPA transactions use the read pool with a WAL file database.
 */
@IntegrationTest
// Checked before loading the context, since the WAL database URL would replace PostgreSQL
@EnabledIfSystemProperty(named = "spring.profiles.active", matches = ".*\\bsqlite\\b.*")
public class SQLiteReadPoolIT {

	@DynamicPropertySource
	static void walDatabase(DynamicPropertyRegistry registry) throws IOException {
		var dir = Files.createTempDirectory("jasper-read-pool");
		dir.toFile().deleteOnExit();
		registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + dir.resolve("db.sqlite") + "?journal_mode=WAL&busy_timeout=10000");
	}

	@Autowired
	DataSource dataSource;

	@Autowired
	PlatformTransactionManager transactionManager;

	@Autowired
	EntityManager em;

	long queryOnly() {
		return ((Number) em.createNativeQuery("PRAGMA query_only").getSingleResult()).longValue();
	}

	@Test
	void testReadOnlyTransactionsUseReadPool() throws Exception {
		assertThat(dataSource).isInstanceOf(SQLiteConfig.ReadWriteDataSource.class);
		var tx = new TransactionTemplate(transactionManager);
		var readTx = new TransactionTemplate(transactionManager);
		readTx.setReadOnly(true);
		assertThat(tx.<Long>execute(s -> queryOnly())).isZero();
		assertThat(readTx.<Long>execute(s -> queryOnly())).isOne();

		var writing = new CountDownLatch(1);
		var done = new CountDownLatch(1);
		try (var executor = Executors.newSingleThreadExecutor()) {
			var writer = executor.submit(() -> tx.executeWithoutResult(s -> {
				em.createNativeQuery("CREATE TABLE read_pool_test (v TEXT)").executeUpdate();
				writing.countDown();
				try {
					done.await(10, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					throw new RuntimeException(e);
				}
			}));
			assertThat(writing.await(10, TimeUnit.SECONDS)).isTrue();

			// The write connection is held, so this would time out if it didn't use the read pool
			var start = System.nanoTime();
			assertThat(readTx.<Object>execute(s -> em.createNativeQuery("SELECT count(*) FROM ref").getSingleResult())).isNotNull();
			assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start)).isLessThan(5);

			done.countDown();
			writer.get(10, TimeUnit.SECONDS);
		}
	}
}
