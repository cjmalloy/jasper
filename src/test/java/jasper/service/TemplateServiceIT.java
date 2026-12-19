package jasper.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.fge.jsonpatch.JsonPatch;
import jasper.IntegrationTest;
import jasper.domain.Template;
import jasper.errors.InvalidPatchException;
import jasper.errors.InvalidQueryException;
import jasper.repository.TemplateRepository;
import jasper.repository.filter.TagFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
public class TemplateServiceIT {

	@Autowired
	TemplateService templateService;

	@Autowired
	TemplateRepository templateRepository;

	@BeforeEach
	void init() {
		templateRepository.deleteAll();
	}

	@Test
	void testCreateTemplateWithSchema() throws IOException {
		var template = new Template();
		template.setTag("test");
		var mapper = new ObjectMapper();
		template.setSchema((ObjectNode) mapper.readTree("""
		{
			"properties": {
				"name": { "type": "string" },
				"age": { "type": "uint32" }
			}
		}"""));

		templateService.create(template);

		assertThat(templateRepository.existsByQualifiedTag("test"))
			.isTrue();
		var fetched = templateRepository.findOneByQualifiedTag("test").get();
		assertThat(fetched.getTag())
			.isEqualTo("test");
	}

	Template template(String tag) {
		var t = new Template();
		t.setTag(tag);
		templateRepository.save(t);
		return t;
	}

	@Test
	void testGetPageRefWithQuery() {
		template("public");
		template("custom");
		template("extra");

		var page = templateService.page(
			TagFilter
				.builder()
				.query("custom")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	@Test
	void testGetEmptyPageRefWithEmptyQuery() {
		template("public");
		template("custom");
		template("extra");

		var page = templateService.page(
			TagFilter
				.builder()
				.query("!@*")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testGetPageRefWithEmptyQueryRoot() {
		template("");
		template("custom");
		template("extra");

		var page = templateService.page(
			TagFilter
				.builder()
				.query("@*")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(3);
	}

	@Test
	void testGetEmptyPageRefWithEmptyQueryRoot() {
		template("");
		template("custom");
		template("extra");

		var page = templateService.page(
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
		template("test");

		var page = templateService.page(
			TagFilter
				.builder()
				.query("!test")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testGetPageWithNotQueryFoundRef() {
		template("public");

		var page = templateService.page(
			TagFilter
				.builder()
				.query("!test")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	Template withConfig(String tag, String config, String defaults, String schema) throws Exception {
		var mapper = new ObjectMapper();
		var t = new Template();
		t.setTag(tag);
		if (config != null) t.setConfig((ObjectNode) mapper.readTree(config));
		if (defaults != null) t.setDefaults((ObjectNode) mapper.readTree(defaults));
		if (schema != null) t.setSchema((ObjectNode) mapper.readTree(schema));
		return templateRepository.save(t);
	}

	List<String> configFiltered(TagFilter filter) {
		return templateService.page(filter, PageRequest.of(0, 10, Sort.by("tag"))).getContent().stream().map(p -> p.getTag()).toList();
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
		assertThatThrownBy(() -> templateService.page(TagFilter.builder().filter(List.of("external->ids:len/after/0")).build(), PageRequest.of(0, 10)))
			.isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> templateService.page(TagFilter.builder().filter(List.of("config->version:num/after/abc")).build(), PageRequest.of(0, 10)))
			.isInstanceOf(InvalidQueryException.class);
	}

	@ParameterizedTest
	@ValueSource(strings = {
		"{\"op\": \"replace\", \"path\": \"/tag\", \"value\": \"other\"}",
		"{\"op\": \"replace\", \"path\": \"/origin\", \"value\": \"@other\"}",
		"{\"op\": \"replace\", \"path\": \"/origin\", \"value\": null}",
	})
	void testPatchCannotRetargetTagOrOrigin(String retarget) throws Exception {
		var mine = new Template();
		mine.setTag("test");
		mine.setName("Mine");
		templateRepository.save(mine);
		var other = new Template();
		other.setTag("other");
		other.setName("Other");
		templateRepository.save(other);
		var otherOrigin = new Template();
		otherOrigin.setTag("test");
		otherOrigin.setOrigin("@other");
		otherOrigin.setName("Other Origin");
		templateRepository.save(otherOrigin);
		var modified = templateRepository.findOneByQualifiedTag("test").get().getModified();

		var patch = new ObjectMapper().readValue("""
			[%s,
			 {"op": "replace", "path": "/name", "value": "Pwned"}]""".formatted(retarget), JsonPatch.class);
		assertThatThrownBy(() -> templateService.patch("test", modified, patch))
			.isInstanceOf(InvalidPatchException.class);

		assertThat(templateRepository.findOneByQualifiedTag("test").get().getName())
			.isEqualTo("Mine");
		assertThat(templateRepository.findOneByQualifiedTag("other").get().getName())
			.isEqualTo("Other");
		assertThat(templateRepository.findOneByQualifiedTag("test@other").get().getName())
			.isEqualTo("Other Origin");
	}
}
