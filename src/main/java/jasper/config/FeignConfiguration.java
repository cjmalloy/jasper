package jasper.config;

import feign.Client;
import feign.hc5.ApacheHttp5Client;
import jasper.client.JasperClient;
import jasper.client.ScimClient;
import jasper.client.TokenClient;
import jasper.component.HttpClientFactory;
import jasper.security.HostCheck;
import jasper.security.HostCheck.Service;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.cloud.openfeign.FeignClientsConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.net.URI;

@Configuration
@EnableFeignClients(basePackages = "jasper")
@Import(FeignClientsConfiguration.class)
public class FeignConfiguration {

    /**
     * Set the Feign specific log level to log client REST requests.
     */
    @Bean
    feign.Logger.Level feignLoggerLevel() {
        return feign.Logger.Level.BASIC;
    }

	@Bean
	public feign.Contract feignContract() {
		return new feign.DefaultContract();
	}

	private static final ScopedValue<Integer> LOCAL_JASPER_PORT = ScopedValue.newInstance();

	public static void withLocalJasperPort(int port, Runnable action) {
		ScopedValue.where(LOCAL_JASPER_PORT, port).run(action);
	}

	@Bean
	public Client feignHttpClient(HttpClientFactory factory, HostCheck hostCheck, Props props) {
		return (request, options) -> {
			var target = request.requestTemplate().feignTarget().type();
			var uri = URI.create(request.url());
			var service = target == JasperClient.class ? Service.JASPER : Service.GENERAL;
			if (target == ScimClient.class || target == TokenClient.class) {
				var overrides = props.getOverride().getSecurity();
				var endpoint = target == ScimClient.class ? overrides.getScimEndpoint() : overrides.getTokenEndpoint();
				service = matchesOverride(uri, endpoint) ? Service.OPERATOR_IDENTITY : Service.SCIM;
			}
			if ("http".equals(uri.getScheme()) && "localhost".equals(uri.getHost()) && uri.getPort() > 0
				&& uri.getPort() == LOCAL_JASPER_PORT.orElse(-1)
				&& target == JasperClient.class) {
				return new ApacheHttp5Client(factory.getLocalClient()).execute(request, options);
			}
			if (uri.getHost() == null) throw new HostCheck.InvalidHostException(request.url());
			// Resolve directly so DNS failures aren't reported as policy rejections
			hostCheck.resolve(service, uri.getHost());
			return new ApacheHttp5Client(factory.getSerialClient(service)).execute(request, options);
		};
	}

	private static boolean matchesOverride(URI request, String endpoint) {
		if (endpoint == null || endpoint.isBlank()) return false;
		var base = URI.create(endpoint).normalize();
		if (base.getHost() == null || !base.resolve("/").equals(request.resolve("/"))) return false;
		var path = request.normalize().getRawPath();
		var prefix = base.getRawPath();
		return path.equals(prefix) || path.startsWith(prefix.endsWith("/") ? prefix : prefix + "/");
	}
}
