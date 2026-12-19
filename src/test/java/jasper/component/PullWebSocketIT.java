package jasper.component;

import jasper.JasperApplication;
import jasper.config.Props;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = JasperApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PullWebSocketIT {
	@Autowired HttpClientFactory factory;
	@Autowired Props props;
	@LocalServerPort int port;

	@Test
	void directSockJsRequiresHostApprovalButTunnelDoesNot() throws Exception {
		var url = URI.create("http://localhost:" + port + "/api/stomp/");
		var direct = factory.getSockJsClient(new TunnelClient.Reservation(url, false, () -> {}));
		assertThatThrownBy(() -> direct.execute(new TextWebSocketHandler(), url.toString()).get(10, TimeUnit.SECONDS))
			.hasRootCauseMessage("Invalid host: localhost");

		var tunnel = factory.getSockJsClient(new TunnelClient.Reservation(url, true, () -> {}));
		try (var session = tunnel.execute(new TextWebSocketHandler(), url.toString()).get(10, TimeUnit.SECONDS)) {
			assertThat(session.isOpen()).isTrue();
		}

		var overrides = props.getOverride().getServer();
		var previous = overrides.getJasperWhitelist();
		overrides.setJasperWhitelist(List.of("localhost"));
		try (var session = direct.execute(new TextWebSocketHandler(), url.toString()).get(10, TimeUnit.SECONDS)) {
			assertThat(session.isOpen()).isTrue();
		} finally {
			overrides.setJasperWhitelist(previous);
		}
	}
}
