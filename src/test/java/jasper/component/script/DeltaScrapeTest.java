package jasper.component.script;

import jakarta.persistence.EntityManager;
import jasper.component.Ingest;
import jasper.component.Scraper;
import jasper.component.Tagger;
import jasper.domain.Ref;
import jasper.repository.RefRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Optional;

import static jasper.domain.Ref.from;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class DeltaScrapeTest {

	static final String URL = "https://example.com/article";
	static final Instant ORIGINAL_PUBLISHED = Instant.parse("2024-01-01T00:00:00Z");
	static final Instant SCRAPED_PUBLISHED = Instant.parse("2024-06-15T10:30:00Z");

	DeltaScrape deltaScrape;
	Scraper scraper;
	Ingest ingest;
	Tagger tagger;
	RefRepository refRepository;
	EntityManager em;

	@BeforeEach
	void init() {
		deltaScrape = new DeltaScrape();
		deltaScrape.scraper = scraper = mock(Scraper.class);
		deltaScrape.ingest = ingest = mock(Ingest.class);
		deltaScrape.tagger = tagger = mock(Tagger.class);
		deltaScrape.refRepository = refRepository = mock(RefRepository.class);
		deltaScrape.em = em = mock(EntityManager.class);
	}

	@Test
	void testNullScrapedPublishedPreservesExistingPublished() throws Exception {
		var existing = from(URL, "", "_plugin/delta/scrape/published");
		existing.setPublished(ORIGINAL_PUBLISHED);
		var web = from(URL, "");
		web.setPublished(null);

		when(scraper.web(URL, "")).thenReturn(web);
		when(refRepository.findOneByUrlAndOrigin(URL, "")).thenReturn(Optional.of(existing));

		deltaScrape.runScript(existing);

		var captor = ArgumentCaptor.forClass(Ref.class);
		verify(ingest).update(eq(""), captor.capture());
		assertThat(captor.getValue().getPublished()).isEqualTo(ORIGINAL_PUBLISHED);
		verify(tagger, never()).attachError(anyString(), anyString(), anyString(), anyString());
	}

	@Test
	void testNonNullScrapedPublishedUpdatesPublished() throws Exception {
		var existing = from(URL, "", "_plugin/delta/scrape/ref");
		existing.setPublished(ORIGINAL_PUBLISHED);
		var web = from(URL, "");
		web.setTitle("Scraped Title");
		web.setPublished(SCRAPED_PUBLISHED);

		when(scraper.web(URL, "")).thenReturn(web);
		when(refRepository.findOneByUrlAndOrigin(URL, "")).thenReturn(Optional.of(existing));

		deltaScrape.runScript(existing);

		var captor = ArgumentCaptor.forClass(Ref.class);
		verify(ingest).update(eq(""), captor.capture());
		assertThat(captor.getValue().getPublished()).isEqualTo(SCRAPED_PUBLISHED);
		assertThat(captor.getValue().getTitle()).isEqualTo("Scraped Title");
	}

	@Test
	void testNullWebResultSkipsUpdate() throws Exception {
		var existing = from(URL, "", "_plugin/delta/scrape/ref");
		existing.setPublished(ORIGINAL_PUBLISHED);

		when(scraper.web(URL, "")).thenReturn(null);

		deltaScrape.runScript(existing);

		verify(ingest, never()).update(anyString(), any(Ref.class));
		verify(tagger, never()).attachError(anyString(), anyString(), anyString(), anyString());
	}
}
