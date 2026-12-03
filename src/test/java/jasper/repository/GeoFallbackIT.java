package jasper.repository;

import jasper.IntegrationTest;
import jasper.config.PostgreSQLDialect;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.test.context.junit.jupiter.DisabledIf;

/**
 * Runs the spatial tests against the PL/pgSQL fallbacks used when PostGIS is not installed.
 */
@IntegrationTest
@DisabledIf(expression = "#{environment.acceptsProfiles(T(org.springframework.core.env.Profiles).of('sqlite'))}", loadContext = true)
public class GeoFallbackIT extends GeoIT {

	@BeforeEach
	void fallback() {
		PostgreSQLDialect.setPostgis(false);
	}

	@AfterEach
	void restore() {
		PostgreSQLDialect.setPostgis(true);
	}
}
