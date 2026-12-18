package jasper.config;

import feign.Client;
import feign.hc5.ApacheHttp5Client;
import jasper.client.JasperClient;
import jasper.client.ScimClient;
import jasper.client.TokenClient;
import jasper.component.HttpClientFactory;
import jasper.security.HostCheck;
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

	private static final ThreadLocal<Integer> LOCAL_JASPER_PORT = new ThreadLocal<>();

	public static void withLocalJasperPort(int port, Runnable action) {
		var previous = LOCAL_JASPER_PORT.get();
		LOCAL_JASPER_PORT.set(port);
		try {
			action.run();
		} finally {
			if (previous == null) LOCAL_JASPER_PORT.remove();
			else LOCAL_JASPER_PORT.set(previous);
		}
	}

	@Bean
	public Client feignHttpClient(HttpClientFactory factory, HostCheck hostCheck) {
		return (request, options) -> {
			var target = request.requestTemplate().feignTarget().type();
			if (target == ScimClient.class || target == TokenClient.class) {
				return new ApacheHttp5Client(factory.getIdentityClient()).execute(request, options);
			}
			var uri = URI.create(request.url());
			if ("http".equals(uri.getScheme()) && "localhost".equals(uri.getHost()) && uri.getPort() > 0
				&& Integer.valueOf(uri.getPort()).equals(LOCAL_JASPER_PORT.get())
				&& target == JasperClient.class) {
				return new ApacheHttp5Client(factory.getLocalClient()).execute(request, options);
			}
			if (!hostCheck.validHost(uri)) throw new HostCheck.InvalidHostException(uri.getHost());
			return new ApacheHttp5Client(factory.getSerialClient()).execute(request, options);
		};
	}
}
