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

import static java.nio.charset.StandardCharsets.UTF_8;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItems;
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
		  body: .body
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
		template("fn/test/echo", Map.of("language", "shell", "script", ECHO));

		mockMvc.perform(post("/api/v1/fn/test/echo")
				.queryParam("q", "a b")
				.header("X-Test", "yes")
				.header("X-Hidden", "no")
				.contentType("text/plain")
				.content("hello")
				.with(csrf().asHeader()))
			.andExpect(status().isOk())
			.andExpect(header().string("Cache-Control", "no-store"))
			.andExpect(jsonPath("$.method").value("POST"))
			.andExpect(jsonPath("$.path").value("/api/v1/fn/test/echo"))
			.andExpect(jsonPath("$.q").value("a b"))
			.andExpect(jsonPath("$.headers").value(hasItems("x-test", "x-hidden")))
			.andExpect(jsonPath("$.body").value("hello"));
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
	void testRequestBodyEncoding() throws Exception {
		// language=Bash
		var script = """
			jq '{response: {body: ({base64: .isBase64Encoded, body: .body, cookie: .headers.cookie} | tojson)}}'
			""";
		template("fn/test/body", Map.of("language", "shell", "script", script));

		mockMvc.perform(post("/api/v1/fn/test/body")
				.header("Cookie", "SESSION=secret")
				.contentType("text/plain; charset=UTF-8")
				.content("caf\u00e9".getBytes(UTF_8))
				.with(csrf().asHeader()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.base64").value(false))
			.andExpect(jsonPath("$.body").value("caf\u00e9"))
			.andExpect(jsonPath("$.cookie").doesNotExist());
		mockMvc.perform(post("/api/v1/fn/test/body")
				.contentType("text/plain; charset=ISO-8859-1")
				.content(new byte[]{ 'c', 'a', 'f', (byte) 0xe9 })
				.with(csrf().asHeader()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.base64").value(true))
			.andExpect(jsonPath("$.body").value("Y2Fm6Q=="));
		mockMvc.perform(post("/api/v1/fn/test/body")
				.content(new byte[]{ (byte) 0x89, 'P', 'N', 'G' })
				.with(csrf().asHeader()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.base64").value(true))
			.andExpect(jsonPath("$.body").value("iVBORw=="));
	}

	@Test
	void testDefaultResponseHeaders() throws Exception {
		// language=Bash
		var script = """
			echo '{"response": {"headers": {"Content-Length": "99"}, "body": "caf\u00e9"}}'
			""";
		template("fn/test/text", Map.of("language", "shell", "script", script));

		mockMvc.perform(get("/api/v1/fn/test/text"))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Type", "text/plain;charset=UTF-8"))
			.andExpect(content().bytes("caf\u00e9".getBytes(UTF_8)));
	}

	@Test
	void testResponseCharsetIsUtf8() throws Exception {
		// language=Bash
		var script = """
			echo '{"response": {"headers": {"Content-Type": "text/html; charset=ISO-8859-1"}, "body": "caf\u00e9"}}'
			""";
		template("fn/test/latin", Map.of("language", "shell", "script", script));

		mockMvc.perform(get("/api/v1/fn/test/latin"))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Type", "text/html;charset=UTF-8"))
			.andExpect(content().bytes("caf\u00e9".getBytes(UTF_8)));
	}

	@Test
	void testResponseTextWithoutCharsetIsUtf8() throws Exception {
		// language=Bash
		var script = """
			echo '{"response": {"headers": {"Content-Type": "text/html"}, "body": "caf\u00e9"}}'
			""";
		template("fn/test/html", Map.of("language", "shell", "script", script));

		mockMvc.perform(get("/api/v1/fn/test/html"))
			.andExpect(status().isOk())
			.andExpect(header().string("Content-Type", "text/html;charset=UTF-8"))
			.andExpect(content().bytes("caf\u00e9".getBytes(UTF_8)));
	}

	@Test
	void testPrivateTemplateWins() throws Exception {
		template("fn/test/private", Map.of("language", "shell", "script", "echo '{\"response\": {\"body\": \"public\"}}'"));
		template("_fn/test/private", Map.of("language", "shell", "script", "echo '{\"response\": {\"body\": \"private\"}}'"));

		mockMvc.perform(get("/api/v1/fn/test/private"))
			.andExpect(status().isOk())
			.andExpect(content().string("private"));
	}

	@Test
	void testFunctionRole() throws Exception {
		template("fn/test/admin", Map.of("role", "ROLE_ADMIN", "language", "shell", "script", "echo '{}'"));

		mockMvc.perform(get("/api/v1/fn/test/admin"))
			.andExpect(status().isForbidden());
	}

	@Test
	void testFunctionNotFound() throws Exception {
		mockMvc.perform(get("/api/v1/fn/test/missing"))
			.andExpect(status().isForbidden());
	}

	@Test
	void testFixedEndpointWins() throws Exception {
		template("fn/oembed/defaults", Map.of("auth", List.of("+plugin/oembed"), "language", "shell", "script", "echo '{\"response\": {\"body\": \"script\"}}'"));

		// Users cannot restore the oEmbed defaults
		mockMvc.perform(post("/api/v1/fn/oembed/defaults")
				.with(csrf().asHeader()))
			.andExpect(status().isForbidden());
	}

	@Test
	void testFixedEndpointNeedsTemplate() throws Exception {
		mockMvc.perform(post("/api/v1/fn/oembed/defaults").with(csrf().asHeader()))
			.andExpect(status().isForbidden());
		mockMvc.perform(post("/api/v1/oembed/defaults").with(csrf().asHeader()))
			.andExpect(status().isForbidden());

		template("fn/oembed/defaults", Map.of("auth", List.of("+plugin/oembed")));

		// Enabled, but users cannot write +plugin/oembed
		mockMvc.perform(post("/api/v1/fn/oembed/defaults").with(csrf().asHeader()))
			.andExpect(status().isForbidden());
		mockMvc.perform(post("/api/v1/oembed/defaults").with(csrf().asHeader()))
			.andExpect(status().isForbidden());
	}

	@Test
	void testFixedEndpointTemplateRole() throws Exception {
		mockMvc.perform(get("/api/v1/fn/oembed").param("url", "https://example.com/missing"))
			.andExpect(status().isForbidden());
		mockMvc.perform(get("/api/v1/oembed").param("url", "https://example.com/missing"))
			.andExpect(status().isForbidden());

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
