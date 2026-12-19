package jasper.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import jasper.client.OembedClient;
import jasper.component.ConfigCache;
import jasper.errors.NotFoundException;
import jasper.plugin.Oembed;
import jasper.security.Auth;
import jasper.security.HostCheck;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OembedServiceTest {
	@Mock OembedClient oembedClient;
	@Mock ConfigCache configs;
	@Mock Auth auth;
	@Mock HostCheck hostCheck;
	@Spy ObjectMapper objectMapper = new ObjectMapper();
	@InjectMocks OembedService oembedService;

	void provider(String endpoint) {
		var e = new Oembed.Endpoints();
		e.setUrl(endpoint);
		e.setSchemes(List.of("https://example.com/*"));
		var p = new Oembed();
		p.setEndpoints(List.of(e));
		when(auth.getOrigin()).thenReturn("");
		when(configs.getAllConfigs("", "+plugin/oembed", Oembed.class)).thenReturn(List.of(p));
	}

	Map<String, String> params() {
		var params = new HashMap<String, String>();
		params.put("url", "https://example.com/video");
		return params;
	}

	@Test
	void rejectsInvalidProviderHost() {
		provider("http://10.0.0.1/oembed.{format}");
		when(hostCheck.validHost(URI.create("http://10.0.0.1/oembed.json"))).thenReturn(false);

		assertThatThrownBy(() -> oembedService.get(params())).isInstanceOf(NotFoundException.class);
		verify(oembedClient, never()).oembed(any(), any());
	}

	@Test
	void fetchesValidProviderHost() {
		provider("https://provider.example/oembed.{format}");
		var uri = URI.create("https://provider.example/oembed.json");
		when(hostCheck.validHost(uri)).thenReturn(true);
		when(oembedClient.oembed(any(), any())).thenReturn("{\"type\":\"video\"}");

		assertThat(oembedService.get(params()).get("type").asText()).isEqualTo("video");
		verify(oembedClient).oembed(uri, Map.of("url", "https://example.com/video", "format", "json"));
	}
}
