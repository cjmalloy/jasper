package jasper.repository;

import jasper.IntegrationTest;
import jasper.domain.Ext;
import jasper.domain.Ref;
import jasper.repository.filter.RefFilter;
import jasper.repository.filter.TagFilter;
import jasper.repository.spec.RefSpec;
import jasper.repository.spec.SortSpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Spatial query integration tests covering PostGIS or the PL/pgSQL fallbacks (PostgreSQL) and Java UDFs (SQLite).
 */
@IntegrationTest
public class GeoIT {

	@Autowired
	RefRepository refRepository;

	@Autowired
	ExtRepository extRepository;

	@Autowired
	ObjectMapper mapper;

	@BeforeEach
	void setup() {
		refRepository.deleteAll();
		extRepository.deleteAll();
	}

	@AfterEach
	void cleanup() {
		refRepository.deleteAll();
		extRepository.deleteAll();
	}

	private Ref saveRef(String url, String pluginTag, String json) throws Exception {
		var ref = new Ref();
		ref.setUrl(url);
		ref.setOrigin("");
		ref.setTitle(url);
		ref.setTags(List.of("public", pluginTag));
		ref.setPublished(Instant.now());
		ref.setModified(Instant.now());
		ObjectNode plugins = mapper.createObjectNode();
		plugins.set(pluginTag, mapper.readTree(json));
		ref.setPlugins(plugins);
		return refRepository.save(ref);
	}

	@Test
	void testBboxAndNearWithMultipleGeoFormats() throws Exception {
		// Empire State Building (GeoJSON Point)
		saveRef("https://example.com/esb", "plugin/geo",
			"""
			{"type":"Point","coordinates":[-73.9857,40.7484]}
			""");
		// Central Park (GeoJSON Feature with Polygon)
		saveRef("https://example.com/cp", "plugin/geo",
			"""
			{"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[-73.9819,40.7681],[-73.9580,40.7644],[-73.9493,40.7969],[-73.9730,40.8006],[-73.9819,40.7681]]]}}
			""");
		// Brooklyn Bridge ({lat, lng})
		saveRef("https://example.com/bk", "plugin/geo",
			"""
			{"lat":40.7061,"lng":-73.9969}
			""");
		// Statue of Liberty ({lat, lon})
		saveRef("https://example.com/sol", "plugin/geo",
			"""
			{"lat":40.6892,"lon":-74.0445}
			""");
		// Eiffel Tower ({latitude, longitude})
		saveRef("https://example.com/paris", "plugin/geo",
			"""
			{"latitude":48.8584,"longitude":2.2945}
			""");
		// Invalid / malformed / out-of-range / missing
		saveRef("https://example.com/invalid-range", "plugin/geo",
			"""
			{"lat":95.0,"lng":200.0}
			""");
		saveRef("https://example.com/invalid-type", "plugin/geo",
			"""
			{"foo":"bar"}
			""");

		// NYC bounding box: matches ESB, Central Park, Brooklyn Bridge, Statue of Liberty (not Paris or invalid)
		var nyc = refRepository.findAll(RefFilter.builder()
			.filter(List.of("plugins->plugin/geo:geo/bbox/-74.1;40.65;-73.9;40.85"))
			.build().spec());
		assertThat(nyc).extracting(Ref::getUrl).containsExactlyInAnyOrder(
			"https://example.com/esb",
			"https://example.com/cp",
			"https://example.com/bk",
			"https://example.com/sol");

		// Tight bbox around Central Park only (polygon intersection)
		var midtown = refRepository.findAll(RefFilter.builder()
			.filter(List.of("plugins->plugin/geo:geo/bbox/-73.97;40.77;-73.96;40.79"))
			.build().spec());
		assertThat(midtown).extracting(Ref::getUrl).containsExactly("https://example.com/cp");

		// Near Empire State Building within 5km: ESB (0m), Central Park (~2.2km), Brooklyn Bridge (~4.8km)
		var nearEsb = refRepository.findAll(RefFilter.builder()
			.filter(List.of("plugins->plugin/geo:geo/near/-73.9857;40.7484;5000"))
			.build().spec());
		assertThat(nearEsb).extracting(Ref::getUrl).containsExactlyInAnyOrder(
			"https://example.com/esb",
			"https://example.com/cp",
			"https://example.com/bk");

		// Malformed distance sorts are rejected instead of sorting the JSON text
		for (var sort : List.of("plugins->plugin/geo:geo(foo;40)", "plugins->plugin/geo:geo(;)", "plugins->plugin/geo:geo(-73.9857;40.7484")) {
			assertThatThrownBy(() -> refRepository.findAll(
				RefSpec.sort(RefFilter.builder().build().spec(), PageRequest.of(0, 20, Sort.by(Sort.Direction.ASC, sort))),
				PageRequest.ofSize(20)))
				.hasStackTraceContaining("geo sort requires coordinates");
		}

		// Distance sort ascending from Empire State Building: ESB -> Central Park -> Brooklyn Bridge -> Statue of Liberty -> Paris -> invalids last
		var sortedAsc = refRepository.findAll(
			RefSpec.sort(RefFilter.builder().build().spec(),
				PageRequest.of(0, 20, Sort.by(Sort.Direction.ASC, "plugins->plugin/geo:geo(-73.9857;40.7484)"))),
			PageRequest.ofSize(20));
		assertThat(sortedAsc.getContent()).extracting(Ref::getUrl).startsWith(
			"https://example.com/esb",
			"https://example.com/cp",
			"https://example.com/bk",
			"https://example.com/sol",
			"https://example.com/paris");
		assertThat(sortedAsc.getContent().subList(5, 7)).extracting(Ref::getUrl).containsExactlyInAnyOrder(
			"https://example.com/invalid-range",
			"https://example.com/invalid-type");
	}

	private List<String> geoUrls(String filter) {
		return refRepository.findAll(RefFilter.builder().filter(List.of(filter)).build().spec())
			.stream().map(Ref::getUrl).toList();
	}

	@Test
	void testJasperUiGeoPlugins() throws Exception {
		saveRef("https://example.com/multipoint", "plugin/geo/features",
			"""
			{"type":"Feature","geometry":{"type":"MultiPoint","coordinates":[[9,9],[11,11]]}}
			""");
		saveRef("https://example.com/line", "plugin/geo/features",
			"""
			{"type":"Feature","geometry":{"type":"LineString","coordinates":[[9,10.5],[11,10.5]]}}
			""");
		saveRef("https://example.com/donut", "plugin/geo/features",
			"""
			{"type":"Feature","geometry":{"type":"Polygon","coordinates":[
				[[5,5],[15,5],[15,15],[5,15],[5,5]],
				[[8,8],[12,8],[12,12],[8,12],[8,8]]]}}
			""");
		saveRef("https://example.com/collection", "plugin/geo/features",
			"""
			{"type":"FeatureCollection","features":[
				{"type":"Feature","geometry":{"type":"Point","coordinates":[0,0]}},
				{"type":"Feature","geometry":{"type":"Point","coordinates":[10.0005,10]},"properties":{"color":"#e53935"}},
				{"type":"Feature","geometry":{"type":"Point","coordinates":[10.0006,10,100]}}]}
			""");
		saveRef("https://example.com/point", "plugin/geo/features",
			"""
			{"type":"Feature","geometry":{"type":"Point","coordinates":[10,11]}}
			""");
		saveRef("https://example.com/unset", "plugin/geo/features",
			"""
			{"type":"Feature","geometry":{"type":"Point","coordinates":[0,0]}}
			""");
		saveRef("https://example.com/draft", "plugin/geo/features",
			"""
			{"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[20,20],[22,20],[22,22]]]}}
			""");

		// Envelope overlaps, but no point is in the box
		assertThat(geoUrls("plugins->plugin/geo/features:geo/bbox/9.9;9.9;10.1;10.1")).containsExactly("https://example.com/collection");
		// Segment crosses the box without a vertex inside
		assertThat(geoUrls("plugins->plugin/geo/features:geo/bbox/9.9;10.4;10.1;10.6")).containsExactly("https://example.com/line");
		// Box inside the polygon, away from the hole
		assertThat(geoUrls("plugins->plugin/geo/features:geo/bbox/6;6;7;7")).containsExactly("https://example.com/donut");
		// [0, 0] Points are unset
		assertThat(geoUrls("plugins->plugin/geo/features:geo/bbox/-0.1;-0.1;0.1;0.1")).isEmpty();
		// Unclosed ring is closed instead of failing the query
		assertThat(geoUrls("plugins->plugin/geo/features:geo/bbox/21.5;20.1;21.9;20.4")).containsExactly("https://example.com/draft");

		// Inside the hole
		assertThat(geoUrls("plugins->plugin/geo/features:geo/near/10;10;1000")).containsExactly("https://example.com/collection");
		// Line is ~55km away at its middle, the point 1 degree north (~110.6km on the spheroid, 111.2km on the sphere)
		assertThat(geoUrls("plugins->plugin/geo/features:geo/near/10;10;110000")).containsExactlyInAnyOrder(
			"https://example.com/collection",
			"https://example.com/line");
		assertThat(geoUrls("plugins->plugin/geo/features:geo/near/10;10;112000")).containsExactlyInAnyOrder(
			"https://example.com/collection",
			"https://example.com/line",
			"https://example.com/point");

		var sorted = refRepository.findAll(
			RefSpec.sort(RefFilter.builder().build().spec(),
				PageRequest.of(0, 20, Sort.by(Sort.Direction.ASC, "plugins->plugin/geo/features:geo(10;10)"))),
			PageRequest.ofSize(20));
		assertThat(sorted.getContent()).extracting(Ref::getUrl).containsExactly(
			"https://example.com/collection",
			"https://example.com/line",
			"https://example.com/point",
			"https://example.com/multipoint",
			"https://example.com/donut",
			"https://example.com/draft",
			"https://example.com/unset");
	}

	@Test
	void testPolygonContainmentAndCoordinateAliases() throws Exception {
		saveRef("https://example.com/arctic", "plugin/geo/polygon",
			"""
			{"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[-10,70],[10,70],[10,80],[-10,80],[-10,70]]]}}
			""");
		// Falls back to lat/lon when lng is null
		saveRef("https://example.com/alias", "plugin/geo/polygon",
			"""
			{"lat":40,"lng":null,"lon":-74}
			""");
		// A non-GeoJSON type field doesn't hide the coordinates
		saveRef("https://example.com/typed-alias", "plugin/geo/polygon",
			"""
			{"type":"place","lat":-33.8568,"lng":151.2153}
			""");

		assertThat(geoUrls("plugins->plugin/geo/polygon:geo/near/0;75;1")).containsExactly("https://example.com/arctic");
		// The antipode of the polygon is not inside it
		assertThat(geoUrls("plugins->plugin/geo/polygon:geo/near/180;-75;1")).isEmpty();
		assertThat(geoUrls("plugins->plugin/geo/polygon:geo/near/-74;40;1")).containsExactly("https://example.com/alias");
		assertThat(geoUrls("plugins->plugin/geo/polygon:geo/near/151.2153;-33.8568;1")).containsExactly("https://example.com/typed-alias");
	}

	@Test
	void testTinyCoordinatesDoNotUnderflow() throws Exception {
		saveRef("https://example.com/tiny-point", "plugin/geo/tiny",
			"""
			{"type":"Point","coordinates":[1e-200,1]}
			""");
		// Not the [0, 0] unset sentinel
		saveRef("https://example.com/tiny-origin", "plugin/geo/tiny",
			"""
			{"type":"Point","coordinates":[1e-200,1e-200]}
			""");
		saveRef("https://example.com/tiny-polygon", "plugin/geo/tiny",
			"""
			{"type":"Polygon","coordinates":[[[1e-200,1e-200],[2e-200,1e-200],[2e-200,3e-200],[1e-200,1e-200]]]}
			""");

		assertThat(geoUrls("plugins->plugin/geo/tiny:geo/near/0;0;1000")).containsExactlyInAnyOrder("https://example.com/tiny-polygon", "https://example.com/tiny-origin");
		assertThat(geoUrls("plugins->plugin/geo/tiny:geo/near/0.000000000000000000000000000001;1;1000")).containsExactly("https://example.com/tiny-point");
		assertThat(geoUrls("plugins->plugin/geo/tiny:geo/bbox/-1;-1;0.000000000000000000000000000001;0.000000000000000000000000000001")).containsExactlyInAnyOrder("https://example.com/tiny-polygon", "https://example.com/tiny-origin");
		var sorted = refRepository.findAll(
			RefSpec.sort(RefFilter.builder().build().spec(),
				PageRequest.of(0, 10, Sort.by(Sort.Direction.ASC, "plugins->plugin/geo/tiny:geo(0;0)"))),
			PageRequest.ofSize(10));
		assertThat(sorted.getContent()).extracting(Ref::getUrl).hasSize(3).endsWith("https://example.com/tiny-point");
	}

	@Test
	void testNestedGeoFieldAndExtGeoFilter() throws Exception {
		saveRef("https://example.com/nested-near", "plugin/place",
			"""
			{"name":"Cafe","location":{"type":"Point","coordinates":[-73.9857,40.7484]}}
			""");
		saveRef("https://example.com/nested-far", "plugin/place",
			"""
			{"name":"Far","location":{"type":"Point","coordinates":[2.2945,48.8584]}}
			""");

		var near = refRepository.findAll(RefFilter.builder()
			.filter(List.of("plugins->plugin/place->location:geo/near/-73.9857;40.7484;1000"))
			.build().spec());
		assertThat(near).extracting(Ref::getUrl).containsExactly("https://example.com/nested-near");

		// Ext config geo query
		var extNear = new Ext();
		extNear.setTag("place/nyc");
		extNear.setOrigin("");
		extNear.setName("NYC");
		extNear.setConfig((ObjectNode) mapper.readTree("""
			{"location":{"lat":40.7484,"lng":-73.9857}}
			"""));
		extRepository.save(extNear);

		var extFar = new Ext();
		extFar.setTag("place/paris");
		extFar.setOrigin("");
		extFar.setName("Paris");
		extFar.setConfig((ObjectNode) mapper.readTree("""
			{"location":{"lat":48.8584,"lng":2.2945}}
			"""));
		extRepository.save(extFar);

		var exts = extRepository.findAll(TagFilter.builder()
			.filter(List.of("config->location:geo/bbox/-74.1;40.65;-73.9;40.85"))
			.build().spec("config"));
		assertThat(exts).extracting(Ext::getTag).containsExactly("place/nyc");

		var sortedExts = extRepository.findAll(
			SortSpec.sortTags(TagFilter.builder().build().spec("config"),
				PageRequest.of(0, 10, Sort.by(Sort.Direction.ASC, "config->location:geo(2.2945;48.8584)")), "config"),
			PageRequest.ofSize(10));
		assertThat(sortedExts.getContent()).extracting(Ext::getTag).containsExactly("place/paris", "place/nyc");

		var sortedDesc = extRepository.findAll(
			SortSpec.sortTags(TagFilter.builder().build().spec("config"),
				PageRequest.of(0, 10, Sort.by(Sort.Direction.DESC, "config->location:geo(2.2945;48.8584)")), "config"),
			PageRequest.ofSize(10));
		assertThat(sortedDesc.getContent()).extracting(Ext::getTag).containsExactly("place/nyc", "place/paris");
	}
}
