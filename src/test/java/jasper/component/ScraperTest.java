package jasper.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jasper.domain.Ref;
import jasper.plugin.Scrape;
import jasper.repository.RefRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static jasper.domain.Ref.from;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class ScraperTest {

	static final String URL = "https://example.com/article";
	static final Instant ORIGINAL_PUBLISHED = Instant.parse("2024-01-01T00:00:00Z");

	Scraper scraper;
	ConfigCache configs;
	Tagger tagger;
	Proxy proxy;
	RefRepository refRepository;
	EntityManager em;
	Scrape config;

	@BeforeEach
	void init() {
		scraper = new Scraper();
		scraper.configs = configs = mock(ConfigCache.class);
		scraper.tagger = tagger = mock(Tagger.class);
		scraper.proxy = proxy = mock(Proxy.class);
		scraper.sanitizer = mock(Sanitizer.class);
		scraper.objectMapper = new ObjectMapper();
		scraper.refRepository = refRepository = mock(RefRepository.class);
		scraper.em = em = mock(EntityManager.class);

		config = new Scrape();
		config.setOpenGraph(true);
		config.setLdJson(true);
		when(configs.getAllConfigs("", "+plugin/scrape", Scrape.class)).thenReturn(List.of());
		when(configs.getConfig("config:scrape-catchall", "", "+plugin/scrape", Scrape.class)).thenReturn(config);
	}

	private Ref existingRef() {
		var ref = from(URL, "");
		ref.setPublished(ORIGINAL_PUBLISHED);
		return ref;
	}

	@Test
	void testUnparseableOpenGraphPublishedDoesNotNullPublished() throws Exception {
		var html = """
			<html><head>
				<title>Test</title>
				<meta property="article:published_time" content="not-a-date"/>
				<meta property="og:article:published_time" content="also-invalid"/>
				<meta property="og:book:release_date" content="bad-date"/>
			</head><body></body></html>
			""";
		when(refRepository.findOneByUrlAndOrigin(URL, "")).thenReturn(Optional.of(existingRef()));
		when(proxy.fetchString(URL, "", true)).thenReturn(html);

		var result = scraper.web(URL, "");

		assertThat(result.getPublished()).isEqualTo(ORIGINAL_PUBLISHED);
	}

	@Test
	void testUnparseableLdJsonPublishedDoesNotNullPublished() throws Exception {
		var html = """
			<html><head>
				<title>Test</title>
				<script type="application/ld+json">
					{"@type": "NewsArticle", "datePublished": "not-a-date"}
				</script>
			</head><body></body></html>
			""";
		when(refRepository.findOneByUrlAndOrigin(URL, "")).thenReturn(Optional.of(existingRef()));
		when(proxy.fetchString(URL, "", true)).thenReturn(html);

		var result = scraper.web(URL, "");

		assertThat(result.getPublished()).isEqualTo(ORIGINAL_PUBLISHED);
	}

	@Test
	void testUnparseableTimeSelectorFallsBackWithoutNullingPublished() throws Exception {
		config.setPublishedSelectors(List.of("time.bad", "span.bad", "time.good"));
		var html = """
			<html><head><title>Test</title></head><body>
				<time class="bad" datetime="not-a-date">bad</time>
				<span class="bad">???</span>
				<time class="good" datetime="2024-06-15T12:30:00+02:00">good</time>
			</body></html>
			""";
		when(refRepository.findOneByUrlAndOrigin(URL, "")).thenReturn(Optional.of(existingRef()));
		when(proxy.fetchString(URL, "", true)).thenReturn(html);

		var result = scraper.web(URL, "");

		assertThat(result.getPublished()).isEqualTo(Instant.parse("2024-06-15T10:30:00Z"));
	}

	@Test
	void testParsesIsoLocalDateInOpenGraph() throws Exception {
		var html = """
			<html><head>
				<title>Test</title>
				<meta property="article:published_time" content="2024-06-15"/>
			</head><body></body></html>
			""";
		when(refRepository.findOneByUrlAndOrigin(URL, "")).thenReturn(Optional.of(existingRef()));
		when(proxy.fetchString(URL, "", true)).thenReturn(html);

		var result = scraper.web(URL, "");

		assertThat(result.getPublished()).isEqualTo(Instant.parse("2024-06-15T00:00:00Z"));
	}
}
