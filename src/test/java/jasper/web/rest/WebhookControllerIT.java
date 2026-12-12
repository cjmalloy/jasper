package jasper.web.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jasper.IntegrationTest;
import jasper.component.Ingest;
import jasper.domain.Ref;
import jasper.domain.Template;
import jasper.repository.RefRepository;
import jasper.repository.TemplateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jasper.repository.spec.RefSpec.hasTag;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.apache.commons.codec.binary.Hex.encodeHexString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
@IntegrationTest
class WebhookControllerIT {

	// language=Bash
	static final String ECHO = """
		jq '{response: {statusCode: 202, body: ((.headers | keys | join(",")) + " " + .body + " " + .requestContext.origin)}}'
		""";

	@Autowired
	MockMvc mockMvc;

	@Autowired
	TemplateRepository templateRepository;

	@Autowired
	RefRepository refRepository;

	@Autowired
	Ingest ingest;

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
	void testTokenAuth() throws Exception {
		template("_webhook/test", "", Map.of("secret", "s3cret", "headers", List.of("x-test"), "language", "shell", "script", ECHO));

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
			.andExpect(content().string("x-test hi "));
	}

	@Test
	void testNoSecretDenied() throws Exception {
		template("_webhook/test", "", Map.of("language", "shell", "script", ECHO));

		mockMvc.perform(post("/pub/api/v1/webhook/test").content("hi"))
			.andExpect(status().isForbidden());
	}

	@Test
	void testHmacAuth() throws Exception {
		template("_webhook/test", "", Map.of(
			"auth", "hmac",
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
			.andExpect(content().string(" " + body + " "));
	}

	@Test
	void testIngest() throws Exception {
		// language=Bash
		var script = """
			echo '{"ref": [{"url": "comment:webhook-test", "title": "From webhook"}]}'
			""";
		template("webhook/test", "", Map.of("auth", "none", "language", "shell", "script", script));

		mockMvc.perform(post("/pub/api/v1/webhook/test?origin=@a").content("hi"))
			.andExpect(status().isNotFound());
		mockMvc.perform(post("/pub/api/v1/webhook/test").content("hi"))
			.andExpect(status().isNoContent());

		assertThat(refRepository.findOneByUrlAndOrigin("comment:webhook-test", "")).isPresent();
	}

	@Test
	void testBareTemplate() throws Exception {
		template("_webhook", "", Map.of("secret", "s3cret", "language", "shell", "script", ECHO));

		mockMvc.perform(post("/pub/api/v1/webhook")
				.header("Authorization", "Bearer s3cret")
				.content("hi"))
			.andExpect(status().isAccepted());
	}

	@Test
	void testOutsideScriptSelectors() throws Exception {
		template("webhook/test", "@a", Map.of("auth", "none", "language", "shell", "script", ECHO));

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
	void testNoWebAccess() throws Exception {
		template("webhook/test", "@z", Map.of("auth", "none", "language", "shell", "script", ECHO));

		mockMvc.perform(post("/pub/api/v1/webhook/test?origin=@z").content("hi"))
			.andExpect(status().isForbidden());
	}

	@Test
	void testSmtpDefault() throws Exception {
		template("_webhook/smtp", "", Map.of("auth", "none"));
		var email = """
			{
			  "date": "2024-01-02 03:04:05 +0000 UTC",
			  "subject": "Hello",
			  "body": { "text": "Hi there" }
			}
			""";

		mockMvc.perform(post("/pub/api/v1/webhook/smtp")
				.contentType(MediaType.APPLICATION_JSON)
				.content(email))
			.andExpect(status().isNoContent());

		var refs = refRepository.findAll(hasTag("plugin/email"));
		assertThat(refs).hasSize(1);
		assertThat(refs.getFirst().getTitle()).isEqualTo("Hello");
		assertThat(refs.getFirst().getComment()).isEqualTo("Hi there");
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = {"ADMIN"})
	void testDeprecatedSmtpNeedsTemplate() throws Exception {
		var email = """
			{ "date": "2024-01-02 03:04:05 +0000 UTC", "subject": "Hello", "body": { "text": "Hi there" } }
			""";

		mockMvc.perform(post("/api/v1/webhook/smtp")
				.with(csrf().asHeader())
				.contentType(MediaType.APPLICATION_JSON)
				.content(email))
			.andExpect(status().isNotFound());

		template("webhook/smtp", "", Map.of("auth", "none"));

		mockMvc.perform(post("/api/v1/webhook/smtp")
				.with(csrf().asHeader())
				.contentType(MediaType.APPLICATION_JSON)
				.content(email))
			.andExpect(status().isNoContent());
	}

	@Test
	void testSmtpThreadsWithinOrigin() throws Exception {
		template("_webhook/smtp", "", Map.of("auth", "none"));
		var other = new Ref();
		other.setUrl("comment:other-origin");
		other.setOrigin("@b");
		other.setTitle("Hello");
		other.setTags(new ArrayList<>(List.of("plugin/email")));
		other.setPublished(Instant.parse("2024-01-01T00:00:00Z"));
		ingest.create("@b", other);
		var email = """
			{
			  "date": "2024-01-02 03:04:05 +0000 UTC",
			  "subject": "Re: Hello",
			  "body": { "text": "Hi there" }
			}
			""";

		mockMvc.perform(post("/pub/api/v1/webhook/smtp")
				.contentType(MediaType.APPLICATION_JSON)
				.content(email))
			.andExpect(status().isNoContent());

		var refs = refRepository.findAll(hasTag("plugin/email")).stream()
			.filter(r -> r.getOrigin().isEmpty())
			.toList();
		assertThat(refs).hasSize(1);
		assertThat(refs.getFirst().getSources()).isNullOrEmpty();
	}

	@Test
	void testSmtpWithoutTemplate() throws Exception {
		mockMvc.perform(post("/pub/api/v1/webhook/smtp")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{}"))
			.andExpect(status().isNotFound());
	}
}
