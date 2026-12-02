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
 * Checks for PostGIS once Liquibase has run, before the server accepts requests.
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
		var available = !new JdbcTemplate(dataSource)
			.queryForList("SELECT 1 FROM pg_proc WHERE proname = 'safe_geom'")
			.isEmpty();
		if (!available) logger.warn("PostGIS is not installed, spatial queries are disabled");
		SortSpec.setGeoAvailable(available);
	}
}
