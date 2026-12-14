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
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.commons.codec.binary.Hex.encodeHexString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@IntegrationTest
class WebhookControllerIT {

	// language=Bash
	static final String ECHO = """
		jq '{response: {statusCode: 202, body: ((.headers["x-test"] // "") + " " + .body)}}'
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

	void template(String tag, String origin, Map<String, Object> config) {
		var t = new Template();
		t.setTag(tag);
		t.setOrigin(origin);
		t.setConfig(objectMapper.convertValue(config, ObjectNode.class));
		templateRepository.save(t);
	}

	@Test
	void testRoleAndTagAuthorization() throws Exception {
		template("webhook/role", "", Map.of("role", "ROLE_ADMIN", "language", "shell", "script", ECHO));
		template("webhook/tags", "", Map.of("auth", List.of("+news"), "language", "shell", "script", ECHO));
		template("webhook/user", "", Map.of("role", "ROLE_USER", "mode", "none", "language", "shell",
			"script", "echo '{\"response\": {\"body\": \"ok\"}}'"));

		mockMvc.perform(post("/pub/api/v1/webhook/role")).andExpect(status().isForbidden());
		mockMvc.perform(post("/pub/api/v1/webhook/tags")).andExpect(status().isForbidden());
		mockMvc.perform(post("/pub/api/v1/webhook/user"))
			.andExpect(status().isOk())
			.andExpect(content().string("ok"));
	}

	@Test
	void testRoleDoesNotReplaceConfiguredSecret() throws Exception {
		template("_webhook/test", "", Map.of("role", "ROLE_USER", "mode", "token", "secret", "s3cret",
			"language", "shell", "script", ECHO));
		mockMvc.perform(post("/pub/api/v1/webhook/test").content("hi"))
			.andExpect(status().isForbidden());
		mockMvc.perform(post("/pub/api/v1/webhook/test").header("Authorization", "Bearer s3cret").content("hi"))
			.andExpect(status().isAccepted());
	}

	@Test
	void testTokenAuth() throws Exception {
		template("_webhook/test", "", Map.of("mode", "token", "secret", "s3cret", "language", "shell", "script", ECHO));

		mockMvc.perform(post("/pub/api/v1/webhook/test").content("hi"))
			.andExpect(status().isForbidden());
		mockMvc.perform(post("/pub/api/v1/webhook/test")
				.header("Authorization", "Bearer wrong")
				.content("hi"))
			.andExpect(status().isForbidden());
		mockMvc.perform(post("/pub/api/v1/webhook/test")
				.header("Authorization", "Bearer s3cret")
				.header("X-Test", "1")
				.content("hi"))
			.andExpect(status().isAccepted())
			.andExpect(content().string("1 hi"));
		mockMvc.perform(post("/pub/api/v1/webhook/test")
				.header("Authorization", "bearer s3cret")
				.content("hi"))
			.andExpect(status().isAccepted());
	}

	@Test
	void testDefaultModeNone() throws Exception {
		template("_webhook/test", "", Map.of("language", "shell", "script", ECHO));

		mockMvc.perform(post("/pub/api/v1/webhook/test").content("hi"))
			.andExpect(status().isAccepted());
	}

	@Test
	void testCredentialsNotPassed() throws Exception {
		// language=Bash
		var script = """
			jq '{response: {body: (.headers | has("authorization") or has("x-token") | tostring)}}'
			""";
		template("_webhook/test", "", Map.of("mode", "token", "secret", "s3cret",
			"language", "shell", "script", script));
		template("_webhook/custom", "", Map.of("mode", "token", "secret", "s3cret", "header", "X-Token", "prefix", "",
			"language", "shell", "script", script));

		mockMvc.perform(post("/pub/api/v1/webhook/test").header("Authorization", "Bearer s3cret"))
			.andExpect(status().isOk())
			.andExpect(content().string("false"));
		mockMvc.perform(post("/pub/api/v1/webhook/custom").header("X-Token", "s3cret"))
			.andExpect(status().isOk())
			.andExpect(content().string("false"));
	}

	@Test
	void testNoSecretDenied() throws Exception {
		template("_webhook/test", "", Map.of("mode", "token", "language", "shell", "script", ECHO));

		mockMvc.perform(post("/pub/api/v1/webhook/test").content("hi"))
			.andExpect(status().isForbidden());
	}

	@Test
	void testHmacAuth() throws Exception {
		template("_webhook/test", "", Map.of(
			"mode", "hmac",
			"secret", "s3cret",
			"header", "X-Hub-Signature-256",
			"prefix", "sha256=",
			"language", "shell",
			"script", ECHO));
		var body = "{\"action\":\"opened\"}";
		var mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec("s3cret".getBytes(UTF_8), "HmacSHA256"));
		var signature = "sha256=" + encodeHexString(mac.doFinal(body.getBytes(UTF_8)));

		mockMvc.perform(post("/pub/api/v1/webhook/test")
				.header("X-Hub-Signature-256", "sha256=00")
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isForbidden());
		mockMvc.perform(post("/pub/api/v1/webhook/test")
				.header("X-Hub-Signature-256", signature)
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isAccepted())
			.andExpect(content().string(" " + body));
	}

	@Test
	void testHmacAuthFormBody() throws Exception {
		template("_webhook/test", "", Map.of(
			"mode", "hmac",
			"secret", "s3cret",
			"language", "shell",
			"script", ECHO));
		// Not in canonical form, so re-encoding the parsed form would break the signature
		var body = "b=hello+world&a=%7e";
		var mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec("s3cret".getBytes(UTF_8), "HmacSHA256"));

		mockMvc.perform(post("/pub/api/v1/webhook/test")
				.header("X-Signature", encodeHexString(mac.doFinal(body.getBytes(UTF_8))))
				.contentType(MediaType.APPLICATION_FORM_URLENCODED)
				.content(body))
			.andExpect(status().isAccepted())
			.andExpect(content().string(" " + body));
	}

	@Test
	void testIngest() throws Exception {
		// language=Bash
		var script = """
			echo '{"ref": [{"url": "comment:webhook-test", "title": "From webhook"}]}'
			""";
		template("webhook/test", "", Map.of("mode", "none", "language", "shell", "script", script));

		mockMvc.perform(post("/pub/api/v1/webhook/test?origin=@a").content("hi"))
			.andExpect(status().isForbidden());
		mockMvc.perform(post("/pub/api/v1/webhook/test").content("hi"))
			.andExpect(status().isNoContent());

		assertThat(refRepository.findOneByUrlAndOrigin("comment:webhook-test", "")).isPresent();
	}

	@Test
	void testBareTemplate() throws Exception {
		template("_webhook", "", Map.of("mode", "token", "secret", "s3cret", "language", "shell", "script", ECHO));

		mockMvc.perform(post("/pub/api/v1/webhook")
				.header("Authorization", "Bearer s3cret")
				.content("hi"))
			.andExpect(status().isAccepted());
	}

	@Test
	void testOutsideScriptSelectors() throws Exception {
		template("webhook/test", "@a", Map.of("mode", "none", "language", "shell", "script", ECHO));

		mockMvc.perform(post("/pub/api/v1/webhook/test?origin=@a").content("hi"))
			.andExpect(status().isForbidden());
	}

	@Test
	void testPublicTemplateSecretDenied() throws Exception {
		template("webhook/test", "", Map.of("secret", "s3cret", "language", "shell", "script", ECHO));

		mockMvc.perform(post("/pub/api/v1/webhook/test")
				.header("Authorization", "Bearer s3cret")
				.content("hi"))
			.andExpect(status().isForbidden());
	}

	@Test
	void testNonWebOriginStillRequiresScriptSelector() throws Exception {
		template("webhook/test", "@z", Map.of("mode", "none", "language", "shell", "script", ECHO));

		mockMvc.perform(post("/pub/api/v1/webhook/test?origin=@z").content("hi"))
			.andExpect(status().isForbidden());
	}

	@Test
	void testNoScriptUsesDefaults() throws Exception {
		template("_webhook/test", "", Map.of("mode", "none"));

		mockMvc.perform(post("/pub/api/v1/webhook/test").content("hi"))
			.andExpect(status().isNoContent());
	}
}
