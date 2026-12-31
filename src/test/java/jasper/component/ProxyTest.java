package jasper.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import jasper.config.JacksonConfiguration;
import jasper.domain.Ref;
import jasper.errors.NotAvailableException;
import jasper.plugin.Cache;
import jasper.repository.RefRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class ProxyTest {

	static final String URL = "cache:file";

	Proxy proxy;
	Tagger tagger;
	Ref ref;

	@BeforeEach
	void init() {
		ReflectionTestUtils.setField(JacksonConfiguration.class, "om", new ObjectMapper());
		proxy = new Proxy();
		proxy.refRepository = mock(RefRepository.class);
		proxy.fetch = mock(Fetch.class);
		proxy.fileCache = Optional.empty();
		proxy.tagger = tagger = mock(Tagger.class);
		ref = new Ref();
		ref.setUrl(URL);
		ref.setOrigin("");
		ref.setPlugin("_plugin/cache", Cache.builder().id("file").mimeType("text/plain").build());
		when(proxy.refRepository.findOneByUrlAndOrigin(URL, "")).thenReturn(Optional.of(ref));
		when(proxy.refRepository.existsByUrlAndOrigin(URL, "")).thenReturn(true);
	}

	@Test
	void testFetchMissingCacheKeepsPlugin() throws Exception {
		when(proxy.fetch.doScrape(URL, "")).thenReturn(null);

		assertThat(proxy.fetch(URL, "")).isNull();
		assertThat(proxy.fetchString(URL, "", false)).isNull();

		verify(tagger, never()).plugin(anyString(), anyString(), anyString(), any());
		verify(tagger, never()).attachError(anyString(), any(Ref.class), anyString(), anyString());
	}

	@Test
	void testFetchErrorKeepsPlugin() throws Exception {
		when(proxy.fetch.doScrape(URL, "")).thenThrow(new NotAvailableException());

		assertThat(proxy.fetch(URL, "")).isNull();
		assertThat(proxy.fetchString(URL, "", false)).isNull();

		verify(tagger, never()).plugin(anyString(), anyString(), anyString(), any());
		verify(tagger).attachError(eq(""), eq(ref), eq("Error Proxying"), anyString());
		verify(tagger).attachError(eq(""), eq(ref), eq("Error Fetching String"), anyString());
	}
}
