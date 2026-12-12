package jasper.web.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jasper.JasperApplication;
import jasper.domain.Template;
import jasper.repository.TemplateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Form bodies are only consumed by a real servlet container, so MockMvc can't catch them.
 */
@SpringBootTest(
	classes = JasperApplication.class,
	webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
	// Separate context: keep its connections from exhausting the test database
	properties = "spring.datasource.hikari.maximum-pool-size=2")
@DirtiesContext
class WebhookFormBodyIT {

	@LocalServerPort
	int port;

	@Autowired
	TemplateRepository templateRepository;

	@Autowired
	ObjectMapper objectMapper;

	@BeforeEach
	void setup() {
		templateRepository.deleteAll();
		var t = new Template();
		t.setTag("webhook/form");
		t.setOrigin("");
		// language=Bash
		var script = """
			jq '{response: {body: .body}}'
			""";
		t.setConfig(objectMapper.convertValue(Map.of("auth", "none", "language", "shell", "script", script), ObjectNode.class));
		templateRepository.save(t);
	}

	@ParameterizedTest
	@ValueSource(strings = {"webhook", "%77ebhook"})
	void testFormBody(String endpoint) throws Exception {
		for (var method : new String[]{ "POST", "PUT", "PATCH", "DELETE" }) {
			var res = HttpClient.newHttpClient().send(HttpRequest.newBuilder()
					.uri(URI.create("http://localhost:" + port + "/pub/api/v1/" + endpoint + "/form?origin="))
					.header("Content-Type", "application/x-www-form-urlencoded")
					.method(method, HttpRequest.BodyPublishers.ofString("a=b&c=d"))
					.build(),
				HttpResponse.BodyHandlers.ofString());

			assertThat(res.statusCode()).as(method).isEqualTo(200);
			assertThat(res.body()).as(method).isEqualTo("a=b&c=d");
		}
	}
}
