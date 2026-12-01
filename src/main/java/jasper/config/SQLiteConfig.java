package jasper.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.DestructionAwareBeanPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.sqlite.Function;
import org.sqlite.SQLiteConnection;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Registers custom SQLite functions that emulate PostgreSQL JSONB functions
 * used in native queries. Only active when the "sqlite" profile is enabled.
 *
 * Wraps the DataSource via BeanPostProcessor so that UDFs are registered on
 * every connection obtained from the pool, surviving connection recycling.
 *
 * SQLite allows a single writer, but in WAL mode readers never block it. The
 * configured Hikari pool (one connection) is kept for writes, and read-only
 * transactions get their own pool of {@code jasper.sqlite-read-pool-size}
 * query-only connections, so a slow read doesn't stall the whole server.
 */
@Configuration
@Profile("sqlite")
public class SQLiteConfig implements DestructionAwareBeanPostProcessor, EnvironmentAware {
	private static final Logger logger = LoggerFactory.getLogger(SQLiteConfig.class);
	private static final ObjectMapper om = new ObjectMapper();
	/**
	 * Same pattern as the tag_value_num PostgreSQL function.
	 */
	private static final Pattern DECIMAL = Pattern.compile("[0-9]{1,30}(?:[.][0-9]{1,30})?");
	/**
	 * Same pattern as the tag_value_dur PostgreSQL function.
	 */
	private static final Pattern ISO_DURATION = Pattern.compile(
		"P(?=[0-9]|T[0-9])(?:([0-9]{1,6})Y)?(?:([0-9]{1,6})M)?(?:([0-9]{1,6})W)?(?:([0-9]{1,6})D)?(?:T(?=[0-9])(?:([0-9]{1,6})H)?(?:([0-9]{1,6})M)?(?:([0-9]{1,9}(?:[.][0-9]{1,9})?)S)?)?");

	private int readPoolSize = 10;
	/**
	 * Spring only destroys the original write pool bean, so close the read pools alongside it.
	 */
	private final Map<HikariDataSource, ReadWriteDataSource> readWrite = new ConcurrentHashMap<>();

	@Override
	public void setEnvironment(Environment env) {
		readPoolSize = Binder.get(env).bind("jasper.sqlite-read-pool-size", Integer.class).orElse(10);
	}

	@Override
	public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
		if (bean instanceof SQLiteUdfDataSource || bean instanceof ReadWriteDataSource) return bean;
		if (bean instanceof HikariDataSource write && readPoolSize > 0) {
			if (isInMemory(write.getJdbcUrl())) {
				logger.info("Not using SQLite read connections with an in-memory database");
			} else {
				logger.info("Using {} SQLite read connections and a single write connection", readPoolSize);
				var ds = new ReadWriteDataSource(write, readPoolSize);
				readWrite.put(write, ds);
				return ds;
			}
		}
		if (bean instanceof DataSource ds) {
			logger.info("Wrapping DataSource to register SQLite UDFs on every connection");
			return new SQLiteUdfDataSource(ds);
		}
		return bean;
	}

	@Override
	public boolean requiresDestruction(Object bean) {
		return bean instanceof HikariDataSource ds && readWrite.containsKey(ds);
	}

	@Override
	public void postProcessBeforeDestruction(Object bean, String beanName) throws BeansException {
		if (bean instanceof HikariDataSource ds) {
			var rw = readWrite.remove(ds);
			if (rw != null) rw.getReadPool().close();
		}
	}

	/**
	 * In-memory databases either aren't shared between connections, or use a
	 * shared cache with table locks instead of WAL, so readers would block the writer.
	 */
	static boolean isInMemory(String url) {
		if (url == null) return false;
		var u = url.toLowerCase();
		return u.contains(":memory:") || u.contains("mode=memory");
	}

	/**
	 * Routes read-only transactions to a separate pool of query-only connections
	 * and everything else to the single write connection.
	 */
	static class ReadWriteDataSource extends LazyConnectionDataSourceProxy implements AutoCloseable {
		private final HikariDataSource write;
		private final HikariDataSource read;

		ReadWriteDataSource(HikariDataSource write, int readPoolSize) {
			this.write = write;
			var config = new HikariConfig();
			write.copyStateTo(config);
			config.setPoolName((write.getPoolName() == null ? "Hikari" : write.getPoolName()) + "-read");
			config.setMaximumPoolSize(readPoolSize);
			// sqlite-jdbc can't change the read-only flag after opening, so guard writes with a pragma instead
			config.setReadOnly(false);
			config.setConnectionInitSql("PRAGMA query_only = true");
			this.read = new HikariDataSource(config);
			setTargetDataSource(new SQLiteUdfDataSource(write));
			setReadOnlyDataSource(new SQLiteUdfDataSource(read));
			setDefaultAutoCommit(write.isAutoCommit());
			setDefaultTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
			afterPropertiesSet();
		}

		HikariDataSource getReadPool() {
			return read;
		}

		@Override
		public void close() {
			read.close();
			write.close();
		}
	}

	/**
	 * DataSource wrapper that registers custom SQLite UDFs on every connection
	 * obtained from the pool. Function.create is idempotent, so re-registering
	 * on reused pooled connections is safe.
	 */
	private static class SQLiteUdfDataSource extends DelegatingDataSource {
		SQLiteUdfDataSource(DataSource delegate) {
			super(delegate);
		}

		@Override
		public Connection getConnection() throws SQLException {
			var conn = super.getConnection();
			registerFunctionsOnConnection(conn);
			return conn;
		}

		@Override
		public Connection getConnection(String username, String password) throws SQLException {
			var conn = super.getConnection(username, password);
			registerFunctionsOnConnection(conn);
			return conn;
		}
	}

	/**
	 * Register all custom functions on the given connection.
	 */
	static void registerFunctionsOnConnection(Connection conn) throws SQLException {
		var sqliteConn = conn.unwrap(SQLiteConnection.class);
		registerJsonbExists(sqliteConn);
		registerIsoDurationSeconds(sqliteConn);
		registerDecimalValue(sqliteConn);
	}

	/**
	 * Registers decimal_value(text) function for SQLite.
	 * Returns the value of an unsigned decimal number (e.g. "37" or "2.5"), or null if it cannot be parsed.
	 */
	private static void registerDecimalValue(SQLiteConnection conn) throws SQLException {
		Function.create(conn, "decimal_value", new Function() {
			@Override
			protected void xFunc() throws SQLException {
				var value = args() < 1 ? null : value_text(0);
				if (value == null || !DECIMAL.matcher(value).matches()) {
					result();
				} else {
					result(Double.parseDouble(value));
				}
			}
		}, Function.FLAG_DETERMINISTIC);
	}

	/**
	 * Registers iso_duration_seconds(text) function for SQLite.
	 * Returns the number of seconds in a case-insensitive ISO-8601 duration (e.g. "pt10m25s"),
	 * or null if it cannot be parsed. Matches PostgreSQL's extract(epoch from interval):
	 * years are 365.25 days and months are 30 days.
	 */
	private static void registerIsoDurationSeconds(SQLiteConnection conn) throws SQLException {
		Function.create(conn, "iso_duration_seconds", new Function() {
			@Override
			protected void xFunc() throws SQLException {
				var seconds = args() < 1 ? null : isoDurationSeconds(value_text(0));
				if (seconds == null) {
					result();
				} else {
					result(seconds);
				}
			}
		}, Function.FLAG_DETERMINISTIC);
	}

	public static Double isoDurationSeconds(String value) {
		if (value == null) return null;
		var m = ISO_DURATION.matcher(value.toUpperCase());
		if (!m.matches()) return null;
		var months = group(m, 1) * 12 + group(m, 2);
		return (months / 12) * 365.25 * 86400
			+ (months % 12) * 30 * 86400
			+ (group(m, 3) * 7 + group(m, 4)) * 86400
			+ group(m, 5) * 3600
			+ group(m, 6) * 60
			+ (m.group(7) == null ? 0 : Double.parseDouble(m.group(7)));
	}

	private static long group(Matcher m, int group) {
		return m.group(group) == null ? 0 : Long.parseLong(m.group(group));
	}

	/**
	 * Registers jsonb_exists(json, key) function for SQLite.
	 * For JSON arrays: returns true if the array contains the key as a value.
	 * For JSON objects: returns true if the object has the key as a field name.
	 */
	private static void registerJsonbExists(SQLiteConnection conn) throws SQLException {
		Function.create(conn, "jsonb_exists", new Function() {
			@Override
			protected void xFunc() throws SQLException {
				if (args() < 2) {
					result(0);
					return;
				}
				var json = value_text(0);
				var key = value_text(1);
				if (json == null || key == null) {
					result(0);
					return;
				}
				try {
					var node = om.readTree(json);
					if (node.isArray()) {
						for (var elem : node) {
							if (elem.isTextual() && elem.asText().equals(key)) {
								result(1);
								return;
							}
						}
					} else if (node.isObject()) {
						if (node.has(key)) {
							result(1);
							return;
						}
					}
					result(0);
				} catch (Exception e) {
					result(0);
				}
			}
		});
	}
}
