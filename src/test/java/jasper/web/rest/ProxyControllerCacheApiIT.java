package jasper.web.rest;

import feign.FeignException;
import jasper.IntegrationTest;
import jasper.client.JasperClient;
import jasper.component.Fetch;
import jasper.component.Fetch.FileRequest;
import jasper.domain.Ref;
import jasper.plugin.Cache;
import jasper.repository.RefRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static jasper.plugin.Cache.getCache;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Without the file-cache profile, cache-backed proxy requests go to the cache API.
 */
@WithMockUser(value = "+user/tester", roles = "USER")
@AutoConfigureMockMvc
@IntegrationTest
@ActiveProfiles({"test", "proxy"})
@TestPropertySource(properties = "jasper.cache-api=http://cache")
class ProxyControllerCacheApiIT {

	static final String URL = "cache:forwarded";
	static final byte[] CONTENT = "forwarded content".getBytes();

	@Autowired
	MockMvc mockMvc;

	@Autowired
	RefRepository refRepository;

	@MockitoBean
	JasperClient jasperClient;

	@MockitoBean
	Fetch fetch;

	@BeforeEach
	void setup() {
		refRepository.deleteAll();
	}

	@Test
	void testFetchForwardsToCacheApi() throws Exception {
		when(jasperClient.fetch(eq(new URI("http://cache")), anyMap(), eq(URL), eq("")))
			.thenReturn(forwardedContent(MediaType.TEXT_PLAIN));

		var result = mockMvc
			.perform(get("/api/v1/proxy").param("url", URL))
			.andExpect(request().asyncStarted())
			.andReturn();
		mockMvc.perform(asyncDispatch(result))
			.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
			.andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, CONTENT.length))
			.andExpect(content().bytes(CONTENT));
	}

	@Test
	void testFetchUncachedUrlScrapesLocally() throws Exception {
		var url = "https://example.com/new";
		var scraped = mock(FileRequest.class);
		when(fetch.doScrape(url, "")).thenReturn(scraped);
		when(scraped.getInputStream()).thenReturn(new ByteArrayInputStream(CONTENT));

		var result = mockMvc.perform(get("/api/v1/proxy").param("url", url))
			.andExpect(request().asyncStarted())
			.andReturn();
		mockMvc.perform(asyncDispatch(result))
			.andExpect(status().isOk())
			.andExpect(content().bytes(CONTENT));
		verifyNoInteractions(jasperClient);
	}

	@Test
	void testFetchRangeUsesForwardedLengthWhenCachedLengthIsMissing() throws Exception {
		saveCache(URL, Cache.builder().id("forwarded").mimeType("text/plain").build());
		when(jasperClient.fetch(any(URI.class), anyMap(), eq(URL), eq("")))
			.thenReturn(forwardedContent(MediaType.TEXT_PLAIN));

		var result = mockMvc.perform(get("/api/v1/proxy").param("url", URL).header(HttpHeaders.RANGE, "bytes=1-3"))
			.andExpect(request().asyncStarted())
			.andReturn();
		mockMvc.perform(asyncDispatch(result))
			.andExpect(status().isPartialContent())
			.andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 1-3/" + CONTENT.length))
			.andExpect(content().bytes(Arrays.copyOfRange(CONTENT, 1, 4)));
	}

	@Test
	void testFetchFirstThumbnailForwardsThumbnailIntent() throws Exception {
		var url = "https://example.com/large.jpg";
		saveCache(url, Cache.builder().id("forwarded").mimeType("image/jpeg").contentLength(5000L).build());
		when(jasperClient.fetchThumbnail(any(URI.class), anyMap(), eq(url), eq("")))
			.thenReturn(forwardedContent(MediaType.IMAGE_PNG));

		var result = mockMvc.perform(get("/api/v1/proxy").param("url", url).param("thumbnail", "true"))
			.andExpect(request().asyncStarted())
			.andReturn();
		mockMvc.perform(asyncDispatch(result))
			.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.IMAGE_PNG))
			.andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, CONTENT.length))
			.andExpect(content().bytes(CONTENT));
	}

	private void saveCache(String url, Cache cache) {
		var ref = new Ref();
		ref.setUrl(url);
		ref.setOrigin("");
		ref.setTags(new ArrayList<>(List.of("_plugin/cache", "internal")));
		ref.setPlugin("_plugin/cache", cache);
		refRepository.save(ref);
	}

	@Test
	void testFetchMissingKeepsCachePlugin() throws Exception {
		saveCache(URL, Cache.builder().id("forwarded").mimeType("text/plain").build());
		when(jasperClient.fetch(any(URI.class), anyMap(), eq(URL), eq("")))
			.thenThrow(mock(FeignException.NotFound.class));

		mockMvc
			.perform(get("/api/v1/proxy").param("url", URL))
			.andExpect(status().isNotFound());

		var after = refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow();
		assertThat(after.getTags()).containsExactlyInAnyOrder("_plugin/cache", "internal");
		assertThat(getCache(after).getId()).isEqualTo("forwarded");
	}

	private ResponseEntity<Resource> forwardedContent(MediaType mediaType) {
		return ResponseEntity.ok().contentType(mediaType).contentLength(CONTENT.length)
			.body(new ByteArrayResource(CONTENT));
	}
}
