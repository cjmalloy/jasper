package jasper;

import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.JdbcDatabaseContainerProvider;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.jdbc.ConnectionUrl;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * {@code jdbc:tc:jasperpostgis:PG_MAJOR} builds {@code postgres:PG_MAJOR} with PostGIS from apt,
 * like {@code docker/postgres/Dockerfile}, since prebuilt PostGIS images lag new PostgreSQL
 * releases and {@code postgis/postgis} is amd64 only.
 */
public class PostgisContainerProvider extends JdbcDatabaseContainerProvider {

	@Override
	public boolean supports(String databaseType) {
		return "jasperpostgis".equals(databaseType);
	}

	@Override
	public JdbcDatabaseContainer newInstance() {
		return newInstance("19");
	}

	@Override
	public JdbcDatabaseContainer newInstance(String tag) {
		var image = new ImageFromDockerfile("jasper/postgis-test:" + tag, false)
			.withDockerfileFromBuilder(b -> b
				.from("postgres:" + tag)
				.run("apt-get update && apt-get install -y --no-install-recommends postgresql-" + tag + "-postgis-3 && rm -rf /var/lib/apt/lists/*")
				.build())
			.get();
		return new PostgreSQLContainer(DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"));
	}

	@Override
	public JdbcDatabaseContainer newInstance(ConnectionUrl connectionUrl) {
		return newInstanceFromConnectionUrl(connectionUrl, "user", "password");
	}
}
