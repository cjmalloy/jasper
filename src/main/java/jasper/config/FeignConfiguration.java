package jasper.config;

import feign.Client;
import feign.hc5.ApacheHttp5Client;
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

	/**
	 * Check every Feign host with HostCheck. Localhost is only reachable through an open SSH tunnel.
	 */
	@Bean
	public Client feignHttpClient(HttpClientFactory factory, HostCheck hostCheck) {
		return (request, options) -> new ApacheHttp5Client(hostCheck.isTunnel(URI.create(request.url()))
			? factory.getTunnelClient()
			: factory.getSerialClient()).execute(request, options);
	}
}
