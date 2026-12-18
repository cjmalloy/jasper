package jasper.client;

import feign.Client;
import feign.QueryMap;
import feign.RequestLine;
import feign.hc5.ApacheHttp5Client;
import jasper.component.HttpClientFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.context.annotation.Bean;

import java.net.URI;
import java.util.Map;

@FeignClient(value = "oembed", configuration = OembedClient.Config.class)
public interface OembedClient {

	@RequestLine("GET")
	String oembed(URI baseUri, @QueryMap Map<String, String> params);

	class Config {
		/**
		 * Use the pooled client so provider DNS and redirects go through HostCheck.
		 */
		@Bean
		Client oembedFeignClient(HttpClientFactory factory) {
			return (request, options) -> new ApacheHttp5Client(factory.getClient()).execute(request, options);
		}
	}
}
