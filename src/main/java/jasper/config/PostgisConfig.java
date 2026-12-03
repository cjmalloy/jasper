package jasper.config;

import jasper.repository.spec.SortSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;

/**
 * Checks for PostGIS once Liquibase has run, before the server accepts requests, and falls back to the
 * PL/pgSQL spatial functions without it.
 */
@Configuration
@Profile("!sqlite")
public class PostgisConfig implements SmartInitializingSingleton {
	private static final Logger logger = LoggerFactory.getLogger(PostgisConfig.class);

	private final DataSource dataSource;

	public PostgisConfig(DataSource dataSource) {
		this.dataSource = dataSource;
	}

	@Override
	public void afterSingletonsInstantiated() {
		var jdbc = new JdbcTemplate(dataSource);
		var postgis = !jdbc.queryForList("SELECT 1 FROM pg_proc WHERE proname = 'safe_geom'").isEmpty();
		var fallback = !jdbc.queryForList("SELECT 1 FROM pg_proc WHERE proname = 'geo_bbox'").isEmpty();
		if (!postgis && fallback) logger.warn("PostGIS is not installed, spatial queries use approximate unindexed functions");
		if (!postgis && !fallback) logger.warn("PostGIS is not installed, spatial queries are disabled");
		PostgreSQLDialect.setPostgis(postgis);
		SortSpec.setGeoAvailable(postgis || fallback);
	}
}
