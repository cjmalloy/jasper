package jasper;

import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.JdbcDatabaseContainerProvider;
import org.testcontainers.jdbc.ConnectionUrl;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * {@code jdbc:tc:jasperpostgis:TAG} uses the multi-arch {@code imresamu/postgis} image, since
 * {@code postgis/postgis} (used by {@code jdbc:tc:postgis}) is amd64 only.
 */
public class PostgisContainerProvider extends JdbcDatabaseContainerProvider {
	private static final DockerImageName IMAGE = DockerImageName.parse("imresamu/postgis").asCompatibleSubstituteFor("postgres");

	@Override
	public boolean supports(String databaseType) {
		return "jasperpostgis".equals(databaseType);
	}

	@Override
	public JdbcDatabaseContainer newInstance() {
		return newInstance("18-3.6");
	}

	@Override
	public JdbcDatabaseContainer newInstance(String tag) {
		return new PostgreSQLContainer(IMAGE.withTag(tag));
	}

	@Override
	public JdbcDatabaseContainer newInstance(ConnectionUrl connectionUrl) {
		return newInstanceFromConnectionUrl(connectionUrl, "user", "password");
	}
}
