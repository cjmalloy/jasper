package jasper.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import jasper.IntegrationTest;
import jasper.domain.Ref;
import jasper.repository.RefRepository;
import jasper.repository.filter.RefFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.concurrent.DelegatingSecurityContextExecutorService;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.util.AopTestUtils;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@WithMockUser("+user/tester")
@IntegrationTest
public class TaggerIT {

	@Autowired
    Tagger tagger;

	@Autowired
	RefRepository refRepository;

	@Autowired
	ObjectMapper objectMapper;

	@Autowired
	Ingest ingest;

	static final String URL = "https://www.example.com/";

	Ref refWithTags(String url, String... tags) {
		var ref = new Ref();
		ref.setUrl(url);
		ref.setTags(new ArrayList<>(List.of(tags)));
		refRepository.save(ref);
		return ref;
	}

	Ref remoteRefWithTags(String url, String origin, String... tags) {
		var ref = new Ref();
		ref.setUrl(url);
		ref.setOrigin(origin);
		ref.setTags(new ArrayList<>(List.of(tags)));
		refRepository.save(ref);
		return ref;
	}

	@BeforeEach
	void init() {
		refRepository.deleteAll();
	}

	@Test
	void testGetResponseRefConcurrentCreate() throws Exception {
		refWithTags(URL, "test");
		var threads = 8;
		var start = new CountDownLatch(1);
		var executor = new DelegatingSecurityContextExecutorService(Executors.newFixedThreadPool(threads));
		try {
			var tasks = new ArrayList<Callable<Ref>>();
			for (var i = 0; i < threads; i++) {
				tasks.add(() -> {
					start.await();
					return tagger.getResponseRef("+user/tester", "", URL);
				});
			}
			var futures = tasks.stream().map(executor::submit).toList();
			start.countDown();
			for (var future : futures) {
				assertThat(future.get(10, TimeUnit.SECONDS).getUrl()).isEqualTo("tag:/user/tester?url=" + URL);
			}
		} finally {
			executor.shutdownNow();
		}
		assertThat(refRepository.existsByUrlAndOrigin("tag:/user/tester?url=" + URL, "")).isTrue();
	}

	@Test
	void testInternalResponseDoesNotModifySource() {
		var source = refWithTags(URL, "test");
		var modified = refRepository.findOneByUrlAndOrigin(URL, "").get().getModified();

		assertThat(tagger.internalResponse("plugin/script/feed", "", URL, "\"abc\"")).isTrue();

		assertThat(tagger.getInternalResponse("plugin/script/feed", "", URL)).isEqualTo("\"abc\"");
		var response = refRepository.findOneByUrlAndOrigin("tag:/plugin/script/feed?url=" + URL, "").get();
		assertThat(response.getSources()).containsExactly(URL);
		assertThat(response.getTags()).containsExactly("internal", "_seal/user/tester");
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getModified()).isEqualTo(modified);
		assertThat(fetched.getTags()).isEqualTo(source.getTags());
		assertThat(fetched.getPlugins()).isNull();
	}

	@Test
	void testInternalResponseUpdate() {
		refWithTags(URL, "test");
		tagger.internalResponse("plugin/script/feed", "", URL, "\"abc\"");

		assertThat(tagger.internalResponse("plugin/script/feed", "", URL, "\"def\"")).isTrue();
		assertThat(tagger.getInternalResponse("plugin/script/feed", "", URL)).isEqualTo("\"def\"");

		assertThat(tagger.internalResponse("plugin/script/feed", "", URL, null)).isTrue();
		assertThat(tagger.getInternalResponse("plugin/script/feed", "", URL)).isNull();
	}

	@Test
	void testGetInternalResponseMissing() {
		assertThat(tagger.getInternalResponse("plugin/script/feed", "", URL)).isNull();
	}

	@Test
	void testDebugRefWriteAttachesLogs() {
		tagger.tag(URL, "", "+plugin/debug");

		var logs = refRepository.findAll().stream()
			.filter(r -> r.hasTag("+plugin/log"))
			.toList();
		assertThat(logs).hasSize(1);
		assertThat(logs.getFirst().getSources()).containsExactly(URL);
		assertThat(logs.getFirst().getTitle()).isEqualTo("+plugin/debug Ingest create");
		assertThat(logs.getFirst().getComment()).contains("jasper.component.Tagger.tag");
	}

	@Test
	void testDebugRefWriteOutsideScriptSelectorsDoesNotAttachLogs() {
		tagger.tag(URL, "@remote", "+plugin/debug");

		assertThat(refRepository.findAll().stream().filter(r -> r.hasTag("+plugin/log")))
			.isEmpty();
	}

	@Test
	void testNonDebugRefWriteDoesNotAttachLogs() {
		tagger.tag(URL, "", "test");

		assertThat(refRepository.findAll().stream().filter(r -> r.hasTag("+plugin/log")))
			.isEmpty();
	}

	@Test
	void testTagRef() {
		tagger.tag(URL, "", "test");

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTags())
			.contains("test");
	}

	@Test
	void testTagExistingRef() {
		refWithTags(URL);

		tagger.tag(URL, "", "test");

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTags())
			.contains("test");
	}

	@Test
	void testTagExistingRefWithInvalidPluginAddsAuditSeal() {
		var ref = refWithTags(URL, "_seal/user/other");
		var plugins = objectMapper.createObjectNode();
		plugins.set("plugin/test", objectMapper.createObjectNode());
		ref.setPlugins(plugins);
		refRepository.save(ref);

		tagger.tag(URL, "", "test");

		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTags())
			.contains("test", "_seal/user/tester")
			.doesNotContain("_seal/user/other");
	}

	@Test
	void testTagRemoteRef() {
		tagger.tag(URL, "@other", "test");

		assertThat(refRepository.existsByUrlAndOrigin(URL, "@other"))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "@other").get();
		assertThat(fetched.getTags())
			.contains("test");
	}

	@Test
	void testTagExistingRemoteRef() {
		remoteRefWithTags(URL, "@other");

		tagger.tag(URL, "@other", "test");

		assertThat(refRepository.existsByUrlAndOrigin(URL, "@other"))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "@other").get();
		assertThat(fetched.getTags())
			.contains("test");
	}

	@Test
	void testSilentPluginRef() {
		tagger.silentPlugin(URL, "Test", "", "plugin/test", objectMapper.createObjectNode());

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTags())
			.contains("plugin/test");
	}

	@Test
	void testSilentPluginExistingRef() {
		refWithTags(URL);

		tagger.silentPlugin(URL, "Test", "", "plugin/test", objectMapper.createObjectNode());

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTags())
			.contains("plugin/test");
	}

	@Test
	void testSilentPluginRemoteRef() {
		tagger.silentPlugin(URL, "Test", "@other", "plugin/test", objectMapper.createObjectNode());

		assertThat(refRepository.existsByUrlAndOrigin(URL, "@other"))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "@other").get();
		assertThat(fetched.getTags())
			.contains("plugin/test");
	}

	@Test
	void testSilentPluginRemoteRefMultiple() {
		tagger.silentPlugin(URL + 1, "Test", "@other", "plugin/test", objectMapper.createObjectNode());
		tagger.silentPlugin(URL + 2, "Test", "@other", "plugin/test", objectMapper.createObjectNode());
		tagger.silentPlugin(URL + 3, "Test", "@other", "plugin/test", objectMapper.createObjectNode());
		tagger.silentPlugin(URL + 4, "Test", "@other", "plugin/test", objectMapper.createObjectNode());

		assertThat(refRepository.existsByUrlAndOrigin(URL + 1, "@other"))
			.isTrue();
		assertThat(refRepository.existsByUrlAndOrigin(URL + 2, "@other"))
			.isTrue();
		assertThat(refRepository.existsByUrlAndOrigin(URL + 3, "@other"))
			.isTrue();
		assertThat(refRepository.existsByUrlAndOrigin(URL + 4, "@other"))
			.isTrue();
		var fetched1 = refRepository.findOneByUrlAndOrigin(URL + 1, "@other").get();
		var fetched2 = refRepository.findOneByUrlAndOrigin(URL + 2, "@other").get();
		var fetched3 = refRepository.findOneByUrlAndOrigin(URL + 3, "@other").get();
		var fetched4 = refRepository.findOneByUrlAndOrigin(URL + 4, "@other").get();
		assertThat(fetched1.getTags())
			.contains("plugin/test");
		assertThat(fetched2.getTags())
			.contains("plugin/test");
		assertThat(fetched3.getTags())
			.contains("plugin/test");
		assertThat(fetched4.getTags())
			.contains("plugin/test");
	}

	@Test
	void testSilentPluginEmptyOriginDoesNotMoveCursor() {
		tagger.silentPlugin(URL + 1, "Test", "@other", "plugin/test", objectMapper.createObjectNode());
		tagger.silentPlugin(URL + 2, "Test", "@other", "plugin/test", objectMapper.createObjectNode());

		assertThat(refRepository.getCursor("@other"))
			.isNull();
		assertThat(refRepository.findOneByUrlAndOrigin(URL + 2, "@other").get().getMetadata().isIgnored())
			.isTrue();
	}

	@Test
	void testSilentPluginIgnoredUntilOverwritten() {
		remoteRefWithTags(URL + 1, "@other");
		var cursor = refRepository.getCursor("@other");
		tagger.silentPlugin(URL + 2, "Test", "@other", "plugin/test", objectMapper.createObjectNode());

		assertThat(refRepository.getCursor("@other"))
			.isEqualTo(cursor);

		var pulled = new Ref();
		pulled.setUrl(URL + 2);
		pulled.setOrigin("@other");
		pulled.setTags(new ArrayList<>(List.of("test")));
		pulled.setModified(Instant.now().plusSeconds(1).truncatedTo(ChronoUnit.MILLIS));
		ingest.push("@other", pulled, false, false);

		var fetched = refRepository.findOneByUrlAndOrigin(URL + 2, "@other").get();
		assertThat(fetched.getMetadata().isIgnored())
			.isFalse();
		assertThat(refRepository.getCursor("@other"))
			.isEqualTo(pulled.getModified());
	}

	@Test
	void testPulledBatchIgnoredUntilCleared() {
		remoteRefWithTags(URL + 1, "@other");
		var cursor = refRepository.getCursor("@other");

		var pulled = new Ref();
		pulled.setUrl(URL + 2);
		pulled.setOrigin("@other");
		pulled.setTags(new ArrayList<>(List.of("test")));
		pulled.setModified(Instant.now().plusSeconds(1).truncatedTo(ChronoUnit.MILLIS));
		ingest.push("@other", pulled, false, false, true);

		assertThat(refRepository.findOneByUrlAndOrigin(URL + 2, "@other").get().getMetadata().isIgnored())
			.isTrue();
		assertThat(refRepository.getCursor("@other"))
			.isEqualTo(cursor);

		refRepository.clearIgnored("@other", pulled.getModified());
		assertThat(refRepository.findOneByUrlAndOrigin(URL + 2, "@other").get().getMetadata().isIgnored())
			.isFalse();
		assertThat(refRepository.getCursor("@other"))
			.isEqualTo(pulled.getModified());
	}

	@Test
	void testSilentPluginNotReplicatedUntilNewerPull() {
		remoteRefWithTags(URL + 1, "@other");
		tagger.silentPlugin(URL + 2, "Test", "@other", "plugin/test", objectMapper.createObjectNode());

		assertThat(refRepository.findAll(RefFilter.builder().origin("@other").ignored(false).build().spec()))
			.extracting(Ref::getUrl)
			.containsExactly(URL + 1);

		var silent = refRepository.findOneByUrlAndOrigin(URL + 2, "@other").get();
		refRepository.clearIgnored("@other", silent.getModified().minusMillis(1));
		assertThat(refRepository.findOneByUrlAndOrigin(URL + 2, "@other").get().getMetadata().isIgnored())
			.isTrue();

		refRepository.clearIgnored("@other", silent.getModified());
		assertThat(refRepository.findOneByUrlAndOrigin(URL + 2, "@other").get().getMetadata().isIgnored())
			.isFalse();
		assertThat(refRepository.getCursor("@other"))
			.isEqualTo(silent.getModified());
	}

	@Test
	void testSilentPluginExistingRemoteRef() {
		remoteRefWithTags(URL, "@other");

		tagger.silentPlugin(URL, "Test", "@other", "plugin/test", objectMapper.createObjectNode());

		assertThat(refRepository.existsByUrlAndOrigin(URL, "@other"))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "@other").get();
		assertThat(fetched.getTags())
			.contains("plugin/test");
	}

	@Test
	void testRemoveAllResponsesSkipsSubOrigins() {
		refWithTags(URL);
		for (var origin : List.of("", "@sub")) {
			var res = new Ref();
			res.setUrl("tag:/user/tester?url=" + URL);
			res.setOrigin(origin);
			res.setSources(new ArrayList<>(List.of(URL)));
			res.setTags(new ArrayList<>(List.of("internal", "+user/tester", "+plugin/user/run")));
			refRepository.save(res);
		}
		var other = new Ref();
		other.setUrl("tag:/user/other?url=" + URL);
		other.setOrigin("@sub");
		other.setSources(new ArrayList<>(List.of(URL)));
		other.setTags(new ArrayList<>(List.of("internal", "+user/other", "+plugin/user/run")));
		refRepository.save(other);

		((Tagger) AopTestUtils.getUltimateTargetObject(tagger)).removeAllResponses(URL, "", "+plugin/user/run");

		assertThat(refRepository.findOneByUrlAndOrigin("tag:/user/tester?url=" + URL, "").get().getTags())
			.doesNotContain("+plugin/user/run");
		assertThat(refRepository.findOneByUrlAndOrigin("tag:/user/tester?url=" + URL, "@sub").get().getTags())
			.contains("+plugin/user/run");
		assertThat(refRepository.findOneByUrlAndOrigin("tag:/user/other?url=" + URL, "@sub").get().getTags())
			.contains("+plugin/user/run");
		assertThat(refRepository.findOneByUrlAndOrigin("tag:/user/other?url=" + URL, ""))
			.isEmpty();
	}

}
