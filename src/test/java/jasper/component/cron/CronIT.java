package jasper.component.cron;

import jasper.IntegrationTest;
import jasper.component.Ingest;
import jasper.domain.Ref;
import jasper.repository.RefRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
public class CronIT {

	static final String URL = "https://www.example.com/feed";
	static final String TAG = "+plugin/test/cron";

	@Autowired
	Cron cron;

	@Autowired
	Ingest ingest;

	@Autowired
	RefRepository refRepository;

	CompletableFuture<Ref> ran;

	@BeforeEach
	void init() {
		refRepository.deleteAll();
		ran = new CompletableFuture<>();
		cron.addCronTag(TAG, ran::complete);
		var feed = new Ref();
		feed.setUrl(URL);
		feed.setTags(new ArrayList<>(List.of("+plugin/cron", TAG)));
		ingest.create("", feed);
	}

	@Test
	void testRegeneratesStaleRunMetadata() throws Exception {
		// Simulate a lost decrement: the count is left over but the run response is gone
		var feed = refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow();
		var cursor = feed.getMetadata().getModified();
		feed.getMetadata().addPlugins(List.of("+plugin/user/run"), null, true);
		refRepository.updateMetadata(URL, "", cursor, feed.getMetadata());

		cron.runSchedule(URL, "");

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow().hasPluginResponse("+plugin/user/run")).isFalse();
		assertThat(ran.get(10, SECONDS).getUrl()).isEqualTo(URL);
	}
}
