package jasper.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.sqlite.Function;
import org.sqlite.SQLiteConnection;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Registers custom SQLite functions that emulate PostgreSQL JSONB functions
 * used in native queries. Only active when the "sqlite" profile is enabled.
 *
 * Wraps the DataSource via BeanPostProcessor so that UDFs are registered on
 * every connection obtained from the pool, surviving connection recycling.
 */
@Configuration
@Profile("sqlite")
public class SQLiteConfig implements BeanPostProcessor {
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

	@Override
	public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
		if (bean instanceof DataSource ds && !(bean instanceof SQLiteUdfDataSource)) {
			logger.info("Wrapping DataSource to register SQLite UDFs on every connection");
			return new SQLiteUdfDataSource(ds);
		}
		return bean;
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
		registerGeoFunctions(sqliteConn);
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

	private static final double EARTH_RADIUS_M = 6_371_008.8;

	/**
	 * Registers geo_bbox, geo_near and geo_distance for SQLite, matching PostGIS safe_geom behavior.
	 */
	private static void registerGeoFunctions(SQLiteConnection conn) throws SQLException {
		Function.create(conn, "geo_bbox", new Function() {
			@Override
			protected void xFunc() throws SQLException {
				if (args() < 5) {
					result(0);
					return;
				}
				var geom = parseGeo(value_text(0));
				if (geom == null) {
					result(0);
					return;
				}
				var minLon = value_double(1);
				var minLat = value_double(2);
				var maxLon = value_double(3);
				var maxLat = value_double(4);
				result(geom.intersectsBbox(minLon, minLat, maxLon, maxLat) ? 1 : 0);
			}
		}, Function.FLAG_DETERMINISTIC);

		Function.create(conn, "geo_near", new Function() {
			@Override
			protected void xFunc() throws SQLException {
				if (args() < 4) {
					result(0);
					return;
				}
				var geom = parseGeo(value_text(0));
				if (geom == null) {
					result(0);
					return;
				}
				var dist = geom.distanceMeters(value_double(1), value_double(2));
				result(dist <= value_double(3) ? 1 : 0);
			}
		}, Function.FLAG_DETERMINISTIC);

		Function.create(conn, "geo_distance", new Function() {
			@Override
			protected void xFunc() throws SQLException {
				if (args() < 3) {
					result();
					return;
				}
				var geom = parseGeo(value_text(0));
				if (geom == null) {
					result();
					return;
				}
				result(geom.distanceMeters(value_double(1), value_double(2)));
			}
		}, Function.FLAG_DETERMINISTIC);
	}

	private record ParsedGeo(List<double[]> points, List<List<double[]>> rings, double minLon, double minLat, double maxLon, double maxLat) {
		boolean intersectsBbox(double bMinLon, double bMinLat, double bMaxLon, double bMaxLat) {
			return maxLon >= bMinLon && minLon <= bMaxLon && maxLat >= bMinLat && minLat <= bMaxLat;
		}

		double distanceMeters(double lon, double lat) {
			for (var ring : rings) {
				if (pointInRing(lon, lat, ring)) return 0.0;
			}
			var min = Double.POSITIVE_INFINITY;
			for (var p : points) {
				var d = haversineMeters(lon, lat, p[0], p[1]);
				if (d < min) min = d;
			}
			return min;
		}
	}

	private static ParsedGeo parseGeo(String json) {
		if (json == null) return null;
		try {
			var node = om.readTree(json);
			if (node == null || !node.isObject()) return null;
			if ("Feature".equals(node.path("type").asText(null))) {
				node = node.get("geometry");
				if (node == null || !node.isObject()) return null;
			}
			var points = new ArrayList<double[]>();
			var rings = new ArrayList<List<double[]>>();
			var type = node.path("type").asText(null);
			if (type != null) {
				if (!extractGeoJson(node, type, points, rings)) return null;
			} else {
				var latNode = node.get("lat");
				var lonNode = node.has("lng") ? node.get("lng") : node.get("lon");
				if (latNode == null || lonNode == null) {
					latNode = node.get("latitude");
					lonNode = node.get("longitude");
				}
				if (latNode == null || lonNode == null || !latNode.isNumber() || !lonNode.isNumber()) return null;
				var lon = lonNode.asDouble();
				var lat = latNode.asDouble();
				if (!validCoord(lon, lat)) return null;
				points.add(new double[]{lon, lat});
			}
			if (points.isEmpty()) return null;
			double minLon = Double.POSITIVE_INFINITY, minLat = Double.POSITIVE_INFINITY;
			double maxLon = Double.NEGATIVE_INFINITY, maxLat = Double.NEGATIVE_INFINITY;
			for (var p : points) {
				if (p[0] < minLon) minLon = p[0];
				if (p[0] > maxLon) maxLon = p[0];
				if (p[1] < minLat) minLat = p[1];
				if (p[1] > maxLat) maxLat = p[1];
			}
			return new ParsedGeo(points, rings, minLon, minLat, maxLon, maxLat);
		} catch (Exception e) {
			return null;
		}
	}

	private static boolean extractGeoJson(JsonNode node, String type, List<double[]> points, List<List<double[]>> rings) {
		var coords = node.get("coordinates");
		return switch (type) {
			case "Point" -> addCoord(coords, points);
			case "MultiPoint", "LineString" -> addCoordArray(coords, points, null);
			case "MultiLineString" -> addNestedCoordArray(coords, points, false, rings);
			case "Polygon" -> addNestedCoordArray(coords, points, true, rings);
			case "MultiPolygon" -> {
				if (coords == null || !coords.isArray() || coords.isEmpty()) yield false;
				for (var poly : coords) {
					if (!addNestedCoordArray(poly, points, true, rings)) yield false;
				}
				yield true;
			}
			case "GeometryCollection" -> {
				var geoms = node.get("geometries");
				if (geoms == null || !geoms.isArray() || geoms.isEmpty()) yield false;
				for (var g : geoms) {
					if (!g.isObject() || !extractGeoJson(g, g.path("type").asText(""), points, rings)) yield false;
				}
				yield true;
			}
			default -> false;
		};
	}

	private static boolean addCoord(JsonNode coord, List<double[]> points) {
		if (coord == null || !coord.isArray() || coord.size() < 2) return false;
		if (!coord.get(0).isNumber() || !coord.get(1).isNumber()) return false;
		var lon = coord.get(0).asDouble();
		var lat = coord.get(1).asDouble();
		if (!validCoord(lon, lat)) return false;
		points.add(new double[]{lon, lat});
		return true;
	}

	private static boolean addCoordArray(JsonNode arr, List<double[]> points, List<double[]> ring) {
		if (arr == null || !arr.isArray() || arr.isEmpty()) return false;
		for (var c : arr) {
			if (!addCoord(c, points)) return false;
			if (ring != null) ring.add(points.getLast());
		}
		return true;
	}

	private static boolean addNestedCoordArray(JsonNode arr, List<double[]> points, boolean isPolygon, List<List<double[]>> rings) {
		if (arr == null || !arr.isArray() || arr.isEmpty()) return false;
		for (int i = 0; i < arr.size(); i++) {
			List<double[]> ring = isPolygon && i == 0 ? new ArrayList<>() : null;
			if (!addCoordArray(arr.get(i), points, ring)) return false;
			if (ring != null) rings.add(ring);
		}
		return true;
	}

	private static boolean validCoord(double lon, double lat) {
		return Double.isFinite(lon) && Double.isFinite(lat)
			&& lon >= -180.0 && lon <= 180.0 && lat >= -90.0 && lat <= 90.0;
	}

	private static boolean pointInRing(double x, double y, List<double[]> ring) {
		boolean inside = false;
		for (int i = 0, j = ring.size() - 1; i < ring.size(); j = i++) {
			double xi = ring.get(i)[0], yi = ring.get(i)[1];
			double xj = ring.get(j)[0], yj = ring.get(j)[1];
			if (((yi > y) != (yj > y)) && (x < (xj - xi) * (y - yi) / (yj - yi) + xi)) {
				inside = !inside;
			}
		}
		return inside;
	}

	private static double haversineMeters(double lon1, double lat1, double lon2, double lat2) {
		double dLat = Math.toRadians(lat2 - lat1);
		double dLon = Math.toRadians(lon2 - lon1);
		double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
			+ Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
			* Math.sin(dLon / 2) * Math.sin(dLon / 2);
		return 2 * EARTH_RADIUS_M * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
	}
}
