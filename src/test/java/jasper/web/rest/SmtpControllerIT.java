package jasper.web.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jasper.IntegrationTest;
import jasper.component.Ingest;
import jasper.config.Props;
import jasper.domain.Ref;
import jasper.domain.Template;
import jasper.repository.RefRepository;
import jasper.repository.TemplateRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jasper.repository.spec.RefSpec.hasTag;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WithMockUser(value = "+user/tester", roles = {"USER"})
@AutoConfigureMockMvc
@IntegrationTest
class SmtpControllerIT {

	static final String EMAIL = """
		{
		  "date": "2024-01-02 03:04:05 +0000 UTC",
		  "subject": "Re: Hello",
		  "body": { "text": "Hi there" }
		}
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

	@Autowired
	Props props;

	@AfterEach
	void cleanup() {
		props.setAllowUserTagHeader(false);
		props.setAllowUserRoleHeader(false);
		props.getOverride().getServer().setScriptSelectors(null);
	}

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
	void testSmtp() throws Exception {
		template("webhook/smtp", Map.of());

		mockMvc.perform(post("/pub/api/v1/webhook/smtp")
				.contentType(MediaType.APPLICATION_JSON)
				.content(EMAIL))
			.andExpect(status().isNoContent());

		var refs = refRepository.findAll(hasTag("plugin/email"));
		assertThat(refs).hasSize(1);
		assertThat(refs.getFirst().getTitle()).isEqualTo("Re: Hello");
		assertThat(refs.getFirst().getComment()).isEqualTo("Hi there");
	}

	@Test
	void testSmtpThreadsWithinOrigin() throws Exception {
		template("_webhook/smtp", Map.of());
		var other = new Ref();
		other.setUrl("comment:other-origin");
		other.setOrigin("@b");
		other.setTitle("Hello");
		other.setTags(new ArrayList<>(List.of("plugin/email")));
		other.setPublished(Instant.parse("2024-01-01T00:00:00Z"));
		ingest.create("@b", other);

		mockMvc.perform(post("/pub/api/v1/webhook/smtp")
				.contentType(MediaType.APPLICATION_JSON)
				.content(EMAIL))
			.andExpect(status().isNoContent());

		var refs = refRepository.findAll(hasTag("plugin/email")).stream()
			.filter(r -> r.getOrigin().isEmpty())
			.toList();
		assertThat(refs).hasSize(1);
		assertThat(refs.getFirst().getSources()).isNullOrEmpty();
	}

	@Test
	void testSmtpLocalOrigin() throws Exception {
		props.getOverride().getServer().setScriptSelectors(List.of("", "@a"));
		var t = new Template();
		t.setTag("webhook/smtp");
		t.setOrigin("@a");
		templateRepository.save(t);

		mockMvc.perform(post("/pub/api/v1/webhook/smtp")
				.header("Local-Origin", "@a")
				.contentType(MediaType.APPLICATION_JSON)
				.content(EMAIL))
			.andExpect(status().isNoContent());

		var refs = refRepository.findAll(hasTag("plugin/email"));
		assertThat(refs).hasSize(1);
		assertThat(refs.getFirst().getOrigin()).isEqualTo("@a");
	}

	@Test
	void testSmtpExplicitDefaultOrigin() throws Exception {
		props.getOverride().getServer().setScriptSelectors(List.of("", "@a"));
		var t = new Template();
		t.setTag("webhook/smtp");
		t.setOrigin("@a");
		templateRepository.save(t);

		// An empty origin selects the default origin, not the Local-Origin
		mockMvc.perform(post("/pub/api/v1/webhook/smtp?origin=")
				.header("Local-Origin", "@a")
				.contentType(MediaType.APPLICATION_JSON)
				.content(EMAIL))
			.andExpect(status().isForbidden());

		assertThat(refRepository.findAll(hasTag("plugin/email"))).isEmpty();
	}

	@Test
	void testSmtpOutsideScriptSelectors() throws Exception {
		var t = new Template();
		t.setTag("webhook/smtp");
		t.setOrigin("@a");
		templateRepository.save(t);

		mockMvc.perform(post("/pub/api/v1/webhook/smtp")
				.header("Local-Origin", "@a")
				.contentType(MediaType.APPLICATION_JSON)
				.content(EMAIL))
			.andExpect(status().isForbidden());

		assertThat(refRepository.findAll(hasTag("plugin/email"))).isEmpty();
	}

	@Test
	void testProxyAdminWithoutCsrf() throws Exception {
		var t = new Template();
		t.setTag("_webhook/smtp");
		t.setOrigin("");
		t.setConfig(objectMapper.createObjectNode().put("role", "ROLE_ADMIN"));
		templateRepository.save(t);
		props.setAllowUserRoleHeader(true);

		mockMvc.perform(post("/pub/api/v1/webhook/smtp")
				.header("User-Role", "ROLE_ADMIN")
				.contentType(MediaType.APPLICATION_JSON)
				.content(EMAIL))
			.andExpect(status().isNoContent());
		assertThat(refRepository.findAll(hasTag("plugin/email"))).extracting(Ref::getOrigin).containsExactly("");
	}

	@Test
	void testSmtpRole() throws Exception {
		template("webhook/smtp", Map.of("role", "ROLE_ADMIN"));

		mockMvc.perform(post("/pub/api/v1/webhook/smtp")
				.contentType(MediaType.APPLICATION_JSON)
				.content(EMAIL))
			.andExpect(status().isForbidden());

		assertThat(refRepository.findAll(hasTag("plugin/email"))).isEmpty();
	}

	@Test
	void testSmtpAuth() throws Exception {
		template("webhook/smtp", Map.of("auth", List.of("+news")));

		mockMvc.perform(post("/pub/api/v1/webhook/smtp")
				.contentType(MediaType.APPLICATION_JSON)
				.content(EMAIL))
			.andExpect(status().isForbidden());
	}

	@Test
	void testSmtpAuthMod() throws Exception {
		template("webhook/smtp", Map.of("auth", List.of("+news")));
		props.setAllowUserTagHeader(true);
		props.setAllowUserRoleHeader(true);

		mockMvc.perform(post("/pub/api/v1/webhook/smtp")
				.header("User-Tag", "+user/tester")
				.header("User-Role", "ROLE_MOD")
				.contentType(MediaType.APPLICATION_JSON)
				.content(EMAIL))
			.andExpect(status().isNoContent());
	}

	@Test
	void testSmtpWithoutTemplate() throws Exception {
		mockMvc.perform(post("/pub/api/v1/webhook/smtp")
				.contentType(MediaType.APPLICATION_JSON)
				.content(EMAIL))
			.andExpect(status().isForbidden());
	}
}
