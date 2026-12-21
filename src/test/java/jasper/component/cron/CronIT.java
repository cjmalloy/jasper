package jasper.component.cron;

import jasper.IntegrationTest;
import jasper.component.Ingest;
import jasper.component.Meta;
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
	Meta meta;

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
		feed.getMetadata().addPlugins(List.of("+plugin/user/run"), null, true);
		refRepository.updateMetadata(URL, "", feed.getModified(), feed.getMetadata());

		cron.runSchedule(URL, "");

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow().hasPluginResponse("+plugin/user/run")).isFalse();
		assertThat(ran.get(10, SECONDS).getUrl()).isEqualTo(URL);
	}

	@Test
	void testCancelsSameOriginStuckRunWithoutRunning() throws Exception {
		var runUrl = "https://www.example.com/run";
		var run = new Ref();
		run.setUrl(runUrl);
		run.setOrigin("");
		run.setSources(new ArrayList<>(List.of(URL)));
		run.setTags(new ArrayList<>(List.of("+plugin/user/run")));
		meta.response("", run);
		refRepository.save(run);
		var feed = refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow();
		feed.getMetadata().addPlugins(List.of("+plugin/user/run"), null, true);
		refRepository.updateMetadata(URL, "", feed.getModified(), feed.getMetadata());

		cron.runSchedule(URL, "");

		var deadline = System.nanoTime() + SECONDS.toNanos(10);
		while (System.nanoTime() < deadline &&
			(refRepository.findOneByUrlAndOrigin(runUrl, "").orElseThrow().hasTag("+plugin/user/run") ||
				refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow().hasPluginResponse("+plugin/user/run") ||
				!refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow().hasPluginResponse("+plugin/log"))) {
			Thread.sleep(20);
		}
		assertThat(refRepository.findOneByUrlAndOrigin(runUrl, "").orElseThrow().hasTag("+plugin/user/run")).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow().hasPluginResponse("+plugin/user/run")).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow().hasPluginResponse("+plugin/log")).isTrue();
		assertThat(ran).isNotDone();
	}

	@Test
	void testRegeneratesStaleRunMetadataWhenOnlySubOriginHasRunResponse() throws Exception {
		var runUrl = "https://www.example.com/remote-run";
		var remoteRun = new Ref();
		remoteRun.setUrl(runUrl);
		remoteRun.setOrigin("@sub");
		remoteRun.setSources(new ArrayList<>(List.of(URL)));
		remoteRun.setTags(new ArrayList<>(List.of("+plugin/user/run")));
		meta.response("", remoteRun);
		refRepository.save(remoteRun);
		var feed = refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow();
		feed.getMetadata().addPlugins(List.of("+plugin/user/run"), null, true);
		refRepository.updateMetadata(URL, "", feed.getModified(), feed.getMetadata());

		cron.runSchedule(URL, "");

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow().hasPluginResponse("+plugin/user/run")).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(runUrl, "@sub").orElseThrow().hasTag("+plugin/user/run")).isTrue();
		assertThat(ran.get(10, SECONDS).getUrl()).isEqualTo(URL);
	}
}
