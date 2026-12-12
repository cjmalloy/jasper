package jasper.web.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jasper.IntegrationTest;
import jasper.domain.Template;
import jasper.repository.RefRepository;
import jasper.repository.TemplateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WithMockUser(value = "+user/tester", roles = {"USER"})
@AutoConfigureMockMvc
@IntegrationTest
class FnControllerIT {

	// language=Bash
	static final String ECHO = """
		jq '{response: {headers: {"Cache-Control": "no-store"}, body: ({
		  method: .httpMethod,
		  path: .path,
		  q: .queryStringParameters.q,
		  headers: (.headers | keys),
		  body: .body,
		  role: .requestContext.role
		} | tojson)}}'
		""";

	@Autowired
	MockMvc mockMvc;

	@Autowired
	TemplateRepository templateRepository;

	@Autowired
	RefRepository refRepository;

	@Autowired
	ObjectMapper objectMapper;

	@BeforeEach
	void setup() {
		templateRepository.deleteAll();
		refRepository.deleteAll();
	}

	void template(String tag, Map<String, Object> config) {
		var t = new Template();
		t.setTag(tag);
		t.setOrigin("");
		t.setConfig(objectMapper.convertValue(config, ObjectNode.class));
		templateRepository.save(t);
	}

	@Test
	void testRunFunction() throws Exception {
		template("fn/test/echo", Map.of("language", "shell", "script", ECHO, "headers", List.of("X-Test")));

		mockMvc.perform(post("/api/v1/fn/test/echo")
				.queryParam("q", "a b")
				.header("X-Test", "yes")
				.header("X-Hidden", "no")
				.contentType("text/plain")
				.content("hello")
				.with(csrf().asHeader()))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Type", "application/json"))
			.andExpect(header().string("Cache-Control", "no-store"))
			.andExpect(jsonPath("$.method").value("POST"))
			.andExpect(jsonPath("$.path").value("/api/v1/fn/test/echo"))
			.andExpect(jsonPath("$.q").value("a b"))
			.andExpect(jsonPath("$.headers.length()").value(1))
			.andExpect(jsonPath("$.headers[0]").value("x-test"))
			.andExpect(jsonPath("$.body").value("hello"))
			.andExpect(jsonPath("$.role").value("ROLE_USER"));
	}

	@Test
	void testFunctionIngestsBundle() throws Exception {
		// language=Bash
		var script = """
			echo '{"ref": [{"url": "comment:fn-test", "title": "From fn"}]}'
			""";
		template("fn/test/bundle", Map.of("language", "shell", "script", script));

		mockMvc.perform(get("/api/v1/fn/test/bundle"))
			.andExpect(status().isNoContent());

		assertThat(refRepository.findOneByUrlAndOrigin("comment:fn-test", "")).isPresent();
	}

	@Test
	void testBareTemplate() throws Exception {
		template("fn", Map.of("language", "shell", "script", ECHO));

		mockMvc.perform(post("/api/v1/fn").with(csrf().asHeader()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.path").value("/api/v1/fn"));
		mockMvc.perform(post("/api/v1/fn/").with(csrf().asHeader()))
			.andExpect(status().isOk());
	}

	@Test
	void testBinaryResponse() throws Exception {
		// language=Bash
		var script = """
			echo '{"response": {"headers": {"Content-Type": "image/png"}, "body": "iVBORw==", "isBase64Encoded": true}}'
			""";
		template("fn/test/image", Map.of("language", "shell", "script", script));

		mockMvc.perform(get("/api/v1/fn/test/image"))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Type", "image/png"))
			.andExpect(content().bytes(new byte[]{ (byte) 0x89, 'P', 'N', 'G' }));
	}

	@Test
	void testPrivateTemplateWins() throws Exception {
		template("fn/test/private", Map.of("language", "shell", "script", "echo '{\"response\": {\"body\": \"public\"}}'"));
		template("_fn/test/private", Map.of("language", "shell", "script", "echo '{\"response\": {\"body\": \"private\"}}'"));

		mockMvc.perform(get("/api/v1/fn/test/private"))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Type", "text/plain"))
			.andExpect(content().string("private"));
	}

	@Test
	void testFunctionRole() throws Exception {
		template("fn/test/admin", Map.of("role", "ROLE_ADMIN", "language", "shell", "script", "echo '{}'"));

		mockMvc.perform(get("/api/v1/fn/test/admin"))
			.andExpect(status().isForbidden());
	}

	@Test
	void testRequestCharset() throws Exception {
		template("fn/test/echo", Map.of("language", "shell", "script", ECHO));

		mockMvc.perform(post("/api/v1/fn/test/echo")
				.contentType("text/plain; charset=ISO-8859-1")
				.content("café".getBytes(ISO_8859_1))
				.with(csrf().asHeader()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.body").value("café"));
	}

	@Test
	void testResponseCharset() throws Exception {
		// language=Bash
		var script = """
			echo '{"response": {"headers": {"Content-Type": "text/plain; charset=ISO-8859-1"}, "body": "café"}}'
			""";
		template("fn/test/latin", Map.of("language", "shell", "script", script));

		mockMvc.perform(post("/api/v1/fn/test/latin").with(csrf().asHeader()))
			.andExpect(status().isOk())
			.andExpect(content().bytes("café".getBytes(ISO_8859_1)));
	}

	@Test
	void testFunctionNotFound() throws Exception {
		mockMvc.perform(get("/api/v1/fn/test/missing"))
			.andExpect(status().isNotFound());
	}

	@Test
	void testFixedEndpointWins() throws Exception {
		template("fn/oembed/defaults", Map.of("language", "shell", "script", "echo '{\"response\": {\"body\": \"script\"}}'"));

		// Users cannot restore the oEmbed defaults
		mockMvc.perform(post("/api/v1/fn/oembed/defaults")
				.with(csrf().asHeader()))
			.andExpect(status().isForbidden());
	}

	@Test
	void testFixedEndpointNeedsTemplate() throws Exception {
		mockMvc.perform(post("/api/v1/fn/oembed/defaults").with(csrf().asHeader()))
			.andExpect(status().isNotFound());
		mockMvc.perform(post("/api/v1/oembed/defaults").with(csrf().asHeader()))
			.andExpect(status().isNotFound());

		template("fn/oembed/defaults", Map.of());

		// Enabled, but users cannot restore the oEmbed defaults
		mockMvc.perform(post("/api/v1/fn/oembed/defaults").with(csrf().asHeader()))
			.andExpect(status().isForbidden());
		mockMvc.perform(post("/api/v1/oembed/defaults").with(csrf().asHeader()))
			.andExpect(status().isForbidden());
	}

	@Test
	void testFixedEndpointTemplateRole() throws Exception {
		mockMvc.perform(get("/api/v1/fn/oembed").param("url", "https://example.com/missing"))
			.andExpect(status().isNotFound());
		mockMvc.perform(get("/api/v1/oembed").param("url", "https://example.com/missing"))
			.andExpect(status().isNotFound());

		template("fn/oembed", Map.of());

		mockMvc.perform(get("/api/v1/fn/oembed").param("url", "https://example.com/missing"))
			.andExpect(status().isOk());

		template("fn/oembed", Map.of("role", "ROLE_ADMIN"));

		mockMvc.perform(get("/api/v1/fn/oembed").param("url", "https://example.com/missing"))
			.andExpect(status().isForbidden());
		mockMvc.perform(get("/api/v1/oembed").param("url", "https://example.com/missing"))
			.andExpect(status().isForbidden());
	}

	@Test
	void testCsrf() throws Exception {
		template("fn/test/csrf", Map.of("language", "shell", "script", "echo '{}'"));

		mockMvc.perform(post("/api/v1/fn/test/csrf"))
			.andExpect(status().isForbidden());
	}
}
