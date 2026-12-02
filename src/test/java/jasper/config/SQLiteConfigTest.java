package jasper.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static jasper.config.SQLiteConfig.isInMemory;
import static jasper.config.SQLiteConfig.isoDurationSeconds;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class SQLiteConfigTest {

	@Test
	void testIsoDurationSeconds() {
		assertThat(isoDurationSeconds("pt10m25s")).isEqualTo(625.0);
		assertThat(isoDurationSeconds("PT1.5S")).isEqualTo(1.5);
		assertThat(isoDurationSeconds("p1w2d")).isEqualTo(9 * 86400.0);
		assertThat(isoDurationSeconds("P1Y2M3W4DT5H6M7.5S")).isEqualTo(38919967.5);
	}

	@Test
	void testIsoDurationSecondsInvalid() {
		assertThat(isoDurationSeconds(null)).isNull();
		assertThat(isoDurationSeconds("")).isNull();
		assertThat(isoDurationSeconds("p")).isNull();
		assertThat(isoDurationSeconds("pt")).isNull();
		assertThat(isoDurationSeconds("p1dt")).isNull();
		assertThat(isoDurationSeconds("pt1x")).isNull();
		assertThat(isoDurationSeconds("37")).isNull();
	}

	@Test
	void testIsInMemory() {
		assertThat(isInMemory("jdbc:sqlite:file:jasper-test?mode=memory&cache=shared")).isTrue();
		assertThat(isInMemory("jdbc:sqlite::memory:")).isTrue();
		assertThat(isInMemory("jdbc:sqlite:/var/lib/jasper/db.sqlite?journal_mode=WAL")).isFalse();
	}

	@Test
	void testReadPoolDoesNotWaitForWriter(@TempDir Path dir) throws Exception {
		var write = new HikariDataSource();
		write.setJdbcUrl("jdbc:sqlite:" + dir.resolve("db.sqlite") + "?journal_mode=WAL&busy_timeout=10000");
		write.setAutoCommit(false);
		write.setMaximumPoolSize(1);
		write.setConnectionTimeout(1000);
		try (var ds = new SQLiteConfig.ReadWriteDataSource(write, 2);
			 var executor = Executors.newSingleThreadExecutor()) {
			var jdbc = new JdbcTemplate(ds);
			var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
			var readTx = new TransactionTemplate(new DataSourceTransactionManager(ds));
			readTx.setReadOnly(true);
			tx.executeWithoutResult(s -> jdbc.execute("CREATE TABLE t (v TEXT)"));

			var writing = new CountDownLatch(1);
			var done = new CountDownLatch(1);
			var writer = executor.submit(() -> tx.executeWithoutResult(s -> {
				jdbc.update("INSERT INTO t VALUES ('a')");
				writing.countDown();
				try {
					done.await(10, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					throw new RuntimeException(e);
				}
			}));
			assertThat(writing.await(10, TimeUnit.SECONDS)).isTrue();

			// The write connection is busy, but reads use their own pool and see the last commit
			assertThat(readTx.<Integer>execute(s -> jdbc.queryForObject("SELECT count(*) FROM t", Integer.class))).isZero();
			assertThat(readTx.<Double>execute(s -> jdbc.queryForObject("SELECT decimal_value('2.5')", Double.class))).isEqualTo(2.5);
			assertThatThrownBy(() -> readTx.executeWithoutResult(s -> jdbc.update("INSERT INTO t VALUES ('b')")))
				.hasMessageContaining("readonly");

			done.countDown();
			writer.get(10, TimeUnit.SECONDS);
			assertThat(readTx.<Integer>execute(s -> jdbc.queryForObject("SELECT count(*) FROM t", Integer.class))).isEqualTo(1);
		}
	}

	@Test
	void testReadPoolClosedWithContext(@TempDir Path dir) {
		var ctx = new AnnotationConfigApplicationContext();
		ctx.getEnvironment().setActiveProfiles("sqlite");
		ctx.register(SQLiteConfig.class);
		ctx.registerBean("dataSource", HikariDataSource.class, () -> {
			var ds = new HikariDataSource();
			ds.setJdbcUrl("jdbc:sqlite:" + dir.resolve("db.sqlite") + "?journal_mode=WAL");
			return ds;
		});
		ctx.refresh();
		var ds = ctx.getBean("dataSource");
		assertThat(ds).isInstanceOf(SQLiteConfig.ReadWriteDataSource.class);
		var read = ((SQLiteConfig.ReadWriteDataSource) ds).getReadPool();
		assertThat(read.isClosed()).isFalse();

		ctx.close();

		assertThat(read.isClosed()).isTrue();
	}
}
