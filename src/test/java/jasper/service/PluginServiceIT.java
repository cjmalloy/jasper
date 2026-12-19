package jasper.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.fge.jsonpatch.JsonPatch;
import jasper.IntegrationTest;
import jasper.domain.Plugin;
import jasper.errors.InvalidPatchException;
import jasper.errors.InvalidQueryException;
import jasper.repository.PluginRepository;
import jasper.repository.filter.TagFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.test.context.support.WithMockUser;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@WithMockUser(value = "admin", roles = "ADMIN")
@IntegrationTest
public class PluginServiceIT {

	@Autowired
	PluginService pluginService;

	@Autowired
	PluginRepository pluginRepository;

	@Autowired
	ObjectMapper objectMapper;

	@BeforeEach
	void init() {
		pluginRepository.deleteAll();
	}

	@Test
	void testCreatePluginWithSchema() throws IOException {
		var plugin = new Plugin();
		plugin.setTag("plugin/test");
		var mapper = new ObjectMapper();
		plugin.setSchema((ObjectNode) mapper.readTree("""
		{
			"properties": {
				"name": { "type": "string" },
				"age": { "type": "uint32" }
			}
		}"""));

		pluginService.create(plugin);

		assertThat(pluginRepository.existsByQualifiedTag("plugin/test"))
			.isTrue();
		var fetched = pluginRepository.findOneByQualifiedTag("plugin/test").get();
		assertThat(fetched.getTag())
			.isEqualTo("plugin/test");
	}

	Plugin plugin(String tag) {
		var t = new Plugin();
		t.setTag(tag);
		pluginRepository.save(t);
		return t;
	}

	@Test
	void testGetPageRefWithQuery() {
		plugin("plugin/public");
		plugin("plugin/custom");
		plugin("plugin/extra");

		var page = pluginService.page(
			TagFilter
				.builder()
				.query("plugin/custom")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	@Test
	void testGetEmptyPageRefWithEmptyQuery() {
		plugin("plugin/custom");
		plugin("plugin/extra");

		var page = pluginService.page(
			TagFilter
				.builder()
				.query("!@*")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testGetPageWithNotQueryRef() {
		plugin("plugin/test");

		var page = pluginService.page(
			TagFilter
				.builder()
				.query("!plugin/test")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testGetPageWithNotQueryFoundRef() {
		plugin("plugin/public");

		var page = pluginService.page(
			TagFilter
				.builder()
				.query("!plugin/test")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	@Test
	void testCreateAndRetrievePluginWithArrayDefaults() throws IOException {
		var plugin = new Plugin();
		plugin.setTag("plugin/test");
		plugin.setDefaults(objectMapper.readTree("[\"x\", \"y\", \"z\"]"));

		pluginService.create(plugin);

		var fetched = pluginRepository.findOneByQualifiedTag("plugin/test").get();
		assertThat(fetched.getDefaults()).isNotNull();
		assertThat(fetched.getDefaults().isArray()).isTrue();
		assertThat(fetched.getDefaults()).hasSize(3);
		assertThat(fetched.getDefaults().get(0).asText()).isEqualTo("x");
		assertThat(fetched.getDefaults().get(1).asText()).isEqualTo("y");
		assertThat(fetched.getDefaults().get(2).asText()).isEqualTo("z");

		var dto = pluginService.get("plugin/test");
		assertThat(dto.getDefaults()).isNotNull();
		assertThat(dto.getDefaults().isArray()).isTrue();
		assertThat(dto.getDefaults().get(0).asText()).isEqualTo("x");
	}

	@Test
	void testCreateAndRetrievePluginWithScalarDefaults() throws IOException {
		var plugin = new Plugin();
		plugin.setTag("plugin/test");
		plugin.setDefaults(objectMapper.readTree("\"scalar-default\""));

		pluginService.create(plugin);

		var fetched = pluginRepository.findOneByQualifiedTag("plugin/test").get();
		assertThat(fetched.getDefaults()).isNotNull();
		assertThat(fetched.getDefaults().isTextual()).isTrue();
		assertThat(fetched.getDefaults().asText()).isEqualTo("scalar-default");

		var dto = pluginService.get("plugin/test");
		assertThat(dto.getDefaults()).isNotNull();
		assertThat(dto.getDefaults().isTextual()).isTrue();
		assertThat(dto.getDefaults().asText()).isEqualTo("scalar-default");
	}

	Plugin withConfig(String tag, String config, String defaults, String schema) throws Exception {
		var mapper = new ObjectMapper();
		var t = new Plugin();
		t.setTag(tag);
		if (config != null) t.setConfig((ObjectNode) mapper.readTree(config));
		if (defaults != null) t.setDefaults((ObjectNode) mapper.readTree(defaults));
		if (schema != null) t.setSchema((ObjectNode) mapper.readTree(schema));
		return pluginRepository.save(t);
	}

	List<String> configFiltered(TagFilter filter) {
		return pluginService.page(filter, PageRequest.of(0, 10, Sort.by("tag"))).getContent().stream().map(p -> p.getTag()).toList();
	}

	@Test
	void testConfigValueFilter() throws Exception {
		withConfig("plugin/a", "{\"version\": 4}", "{\"size\": 1}", "{\"properties\": {\"x\": {\"type\": \"string\"}}}");
		withConfig("plugin/b", "{\"version\": 2}", "{\"size\": 5}", null);
		withConfig("plugin/c", "{\"version\": \"x\"}", null, null);

		assertThat(configFiltered(TagFilter.builder().filter(List.of("config->version:num/after/3")).build()))
			.containsExactly("plugin/a");
		assertThat(configFiltered(TagFilter.builder().filter(List.of("defaults->size:num/before/3")).build()))
			.containsExactly("plugin/a");
		assertThat(configFiltered(TagFilter.builder().filter(List.of("schema->properties->x->type/after/r")).build()))
			.containsExactly("plugin/a");
		assertThat(configFiltered(TagFilter.builder()
				.filter(List.of("config->version:num/after/1", "defaults->size:num/before/3")).build()))
			.containsExactly("plugin/a");
	}

	@Test
	void testInvalidConfigValueFilter() {
		assertThatThrownBy(() -> pluginService.page(TagFilter.builder().filter(List.of("external->ids:len/after/0")).build(), PageRequest.of(0, 10)))
			.isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> pluginService.page(TagFilter.builder().filter(List.of("config->version:num/after/abc")).build(), PageRequest.of(0, 10)))
			.isInstanceOf(InvalidQueryException.class);
	}

	@Test
	void testPatchCannotRetargetOriginNullConcatenation() throws Exception {
		plugin("plugin/testnull");
		var modified = pluginRepository.findOneByQualifiedTag("plugin/testnull").get().getModified();

		var patch = new ObjectMapper().readValue("""
			[{"op": "replace", "path": "/tag", "value": "plugin/test"},
			 {"op": "replace", "path": "/origin", "value": null}]""", JsonPatch.class);
		assertThatThrownBy(() -> pluginService.patch("plugin/testnull", modified, patch))
			.isInstanceOf(InvalidPatchException.class);
	}

	@Test
	void testPatchCannotRetargetOrigin() throws Exception {
		var mine = new Plugin();
		mine.setTag("plugin/test");
		mine.setName("Mine");
		pluginRepository.save(mine);
		var other = new Plugin();
		other.setTag("plugin/test");
		other.setOrigin("@other");
		other.setName("Other");
		pluginRepository.save(other);
		var modified = pluginRepository.findOneByQualifiedTag("plugin/test").get().getModified();

		var patch = new ObjectMapper().readValue("""
			[{"op": "replace", "path": "/origin", "value": "@other"},
			 {"op": "replace", "path": "/name", "value": "Pwned"}]""", JsonPatch.class);
		assertThatThrownBy(() -> pluginService.patch("plugin/test", modified, patch))
			.isInstanceOf(InvalidPatchException.class);

		assertThat(pluginRepository.findOneByQualifiedTag("plugin/test").get().getName())
			.isEqualTo("Mine");
		assertThat(pluginRepository.findOneByQualifiedTag("plugin/test@other").get().getName())
			.isEqualTo("Other");
	}
}
