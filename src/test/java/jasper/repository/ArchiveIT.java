package jasper.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jasper.IntegrationTest;
import jasper.component.Backup;
import jasper.component.ConfigCache;
import jasper.component.Ingest;
import jasper.component.IngestExt;
import jasper.component.IngestPlugin;
import jasper.component.IngestTemplate;
import jasper.component.IngestUser;
import jasper.component.Messages;
import jasper.component.Meta;
import jasper.component.Tagger;
import jasper.component.channel.TunnelServer;
import jasper.domain.Ext;
import jasper.domain.External;
import jasper.domain.Plugin;
import jasper.domain.Ref;
import jasper.domain.Ref_;
import jasper.domain.Template;
import jasper.domain.User;
import jasper.domain.proj.RefView;
import jasper.errors.AlreadyExistsException;
import jasper.errors.InvalidTemplateException;
import jasper.errors.ModifiedException;
import jasper.errors.NotFoundException;
import jasper.errors.ValidationErrors;
import jasper.repository.filter.RefFilter;
import jasper.repository.filter.TagFilter;
import jasper.repository.filter.TagQuery;
import jasper.service.BackupService;
import jasper.service.ExtService;
import jasper.service.PluginService;
import jasper.service.RefService;
import jasper.service.TemplateService;
import jasper.service.UserService;
import jasper.service.dto.RefDto;
import jasper.util.Archive;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.verification.VerificationMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;

import static jasper.repository.spec.OriginSpec.isOrigin;
import static jasper.repository.spec.RefSpec.isUrl;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.data.domain.Sort.by;
import static org.springframework.test.util.AopTestUtils.getUltimateTargetObject;
import static org.springframework.test.util.ReflectionTestUtils.invokeMethod;

@IntegrationTest
@ActiveProfiles({"archive", "test"})
@DisabledIfSystemProperty(named = "spring.profiles.active", matches = ".*sqlite.*")
@WithMockUser(value = "+user/tester", roles = "ADMIN")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
// Close the connection pool after this class so cached contexts don't exhaust Postgres connections
@DirtiesContext
public class ArchiveIT {
	static final String URL = "https://www.example.com/";

	/**
	 * Use a separate database since the archive migration is one-way. Keep the same image as the
	 * default datasource, since PostGIS detection is static and would leak into cached contexts.
	 */
	@DynamicPropertySource
	static void archiveDatabase(DynamicPropertyRegistry registry) {
		var url = System.getenv().getOrDefault("SPRING_DATASOURCE_URL", "jdbc:tc:postgresql:19:///jasper?TC_TMPFS=/testtmpfs:rw");
		registry.add("spring.datasource.url", () -> url.replaceFirst("/jasper(\\?|$)", "/jasper-archive$1"));
	}

	@Autowired
	Ingest ingest;

	@Autowired
	RefRepository refRepository;

	@Autowired
	BackfillRepository backfillRepository;

	@Autowired
	ExtRepository extRepository;

	@Autowired
	UserRepository userRepository;

	@Autowired
	PluginRepository pluginRepository;

	@Autowired
	TemplateRepository templateRepository;

	@Autowired
	IngestExt ingestExt;

	@Autowired
	IngestUser ingestUser;

	@Autowired
	IngestPlugin ingestPlugin;

	@Autowired
	IngestTemplate ingestTemplate;

	@Autowired
	PlatformTransactionManager transactionManager;

	@Autowired
	RefService refService;

	@Autowired
	ExtService extService;

	@Autowired
	UserService userService;

	@Autowired
	PluginService pluginService;

	@Autowired
	TemplateService templateService;

	@Autowired
	ConfigCache configCache;

	@Autowired
	Backup backup;

	@Autowired
	Meta meta;

	@Autowired
	Tagger tagger;

	@Autowired
	BackupService backupService;

	@MockitoSpyBean
	Messages messages;

	Instant now;

	@BeforeEach
	void init() {
		refRepository.deleteAll();
		extRepository.deleteAll();
		userRepository.deleteAll();
		pluginRepository.deleteAll();
		templateRepository.deleteAll();
		now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
		configCache.clearPluginCache();
		clearInvocations(messages);
	}

	@AfterEach
	void resetClock() {
		kinds().forEach(k -> k.setClock(Clock.systemUTC()));
	}

	List<VersionKind> kinds() {
		return VersionKind.all(
			ingest, refRepository, refService,
			ingestExt, extRepository, extService,
			ingestUser, userRepository, userService,
			ingestPlugin, pluginRepository, pluginService,
			ingestTemplate, templateRepository, templateService,
			configCache);
	}

	List<VersionKind> tagKinds() {
		return kinds().stream().filter(VersionKind::hasDeletor).toList();
	}

	static VerificationMode sent() {
		return timeout(2000).times(1);
	}

	static VerificationMode notSent() {
		return after(300).never();
	}

	Ref ref(String origin, String title, Instant modified, String ...tags) {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setOrigin(origin);
		ref.setTitle(title);
		ref.setTags(new ArrayList<>(List.of(tags)));
		ref.setModified(modified);
		return ref;
	}

	void push(String origin, String title, Instant modified, String ...tags) {
		ingest.push("", ref(origin, title, modified, tags), false, false);
	}

	Ref version(String origin, Instant modified) {
		return refRepository.findAll(isUrl(URL).and(isOrigin(origin))).stream()
			.filter(r -> r.getModified().equals(modified))
			.findFirst()
			.orElseThrow();
	}

	Ext ext(String name, Instant modified) {
		var ext = new Ext();
		ext.setTag("test");
		ext.setName(name);
		ext.setModified(modified);
		return ext;
	}

	@Test
	void testPushNewerVersionMarksOlderObsolete() {
		push("", "First", now.minusSeconds(10));
		push("", "Second", now);

		assertThat(refRepository.count())
			.isEqualTo(2);
		assertThat(version("", now.minusSeconds(10)).getMetadata().isObsolete())
			.isTrue();
		assertThat(version("", now).getMetadata().isObsolete())
			.isFalse();
	}

	@Test
	void testFindOneReturnsNewestVersion() {
		push("", "First", now.minusSeconds(10));
		push("", "Second", now);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, ""))
			.get()
			.extracting(Ref::getTitle)
			.isEqualTo("Second");
		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
	}

	@Test
	void testPushOutOfOrder() {
		push("", "Second", now);
		push("", "First", now.minusSeconds(10));

		assertThat(refRepository.count())
			.isEqualTo(2);
		assertThat(refRepository.findOneByUrlAndOrigin(URL, ""))
			.get()
			.extracting(Ref::getTitle)
			.isEqualTo("Second");
		assertThat(version("", now).getMetadata().isObsolete())
			.isFalse();
		assertThat(version("", now.minusSeconds(10)).getMetadata().isObsolete())
			.isTrue();
	}

	@Test
	void testDeleteNoticeBecomesCurrentVersion() {
		push("", "First", now.minusSeconds(20));
		push("", "Second", now.minusSeconds(10));
		push("", "", now, "internal", "plugin/delete");

		assertThat(refRepository.count())
			.isEqualTo(3);
		assertThat(refRepository.findOneByUrlAndOrigin(URL, ""))
			.get()
			.satisfies(r -> assertThat(r.getTags()).containsExactly("internal", "plugin/delete", "_seal/user/tester"))
			.satisfies(r -> assertThat(r.getMetadata().isObsolete()).isFalse());
		assertThat(version("", now.minusSeconds(20)).getMetadata().isObsolete())
			.isTrue();
		assertThat(version("", now.minusSeconds(10)).getMetadata().isObsolete())
			.isTrue();
	}

	@Test
	void testObsoleteFilterExcludesOlderVersions() {
		push("", "First", now.minusSeconds(10));
		push("", "Second", now);

		assertThat(refRepository.findAll(RefFilter.builder().obsolete(false).build().spec()))
			.extracting(Ref::getTitle)
			.containsExactly("Second");
		assertThat(refRepository.findAll(RefFilter.builder().obsolete(true).build().spec()))
			.extracting(Ref::getTitle)
			.containsExactly("First");
	}

	@Test
	void testOtherOriginParticipatesInObsolete() {
		push("", "First", now.minusSeconds(20));
		push("", "Second", now.minusSeconds(10));
		push("@other", "Other", now);

		assertThat(refRepository.count())
			.isEqualTo(3);
		assertThat(version("@other", now).getMetadata().isObsolete())
			.isFalse();
		assertThat(version("", now.minusSeconds(10)).getMetadata().isObsolete())
			.isTrue();
		assertThat(version("", now.minusSeconds(20)).getMetadata().isObsolete())
			.isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, ""))
			.get()
			.extracting(Ref::getTitle)
			.isEqualTo("Second");
	}

	@Test
	void testOlderOtherOriginIsObsolete() {
		push("@other", "Other", now.minusSeconds(20));
		push("", "First", now.minusSeconds(10));
		push("", "Second", now);

		assertThat(version("", now).getMetadata().isObsolete())
			.isFalse();
		assertThat(version("", now.minusSeconds(10)).getMetadata().isObsolete())
			.isTrue();
		assertThat(version("@other", now.minusSeconds(20)).getMetadata().isObsolete())
			.isTrue();
	}

	@Test
	void testUpdateMetadataOnlyChangesTargetedVersion() {
		push("", "First", now.minusSeconds(10));
		push("", "Second", now);
		var older = version("", now.minusSeconds(10));
		var before = version("", now).getMetadata();

		older.getMetadata().setResponses(new ArrayList<>(List.of("https://www.example.com/response")));
		assertThat(refRepository.updateMetadata(URL, "", older.getModified(), older.getMetadata()))
			.isEqualTo(1);

		assertThat(version("", now.minusSeconds(10)).getMetadata())
			.satisfies(m -> assertThat(m.getResponses()).containsExactly("https://www.example.com/response"))
			.satisfies(m -> assertThat(m.isObsolete()).isTrue());
		assertThat(version("", now).getMetadata())
			.satisfies(m -> assertThat(m.getResponses()).isEqualTo(before.getResponses()))
			.satisfies(m -> assertThat(m.isObsolete()).isFalse());
	}

	@Test
	void testMarkCascadeOnlyChangesTargetedVersion() {
		push("", "First", now.minusSeconds(10));
		push("", "Second", now);

		assertThat(refRepository.markCascade(URL, "", now))
			.isEqualTo(1);

		assertThat(version("", now).getMetadata().isCascade())
			.isTrue();
		assertThat(version("", now.minusSeconds(10)).getMetadata())
			.satisfies(m -> assertThat(m.isCascade()).isFalse())
			.satisfies(m -> assertThat(m.isObsolete()).isTrue());
	}

	@Test
	void testBackfillOnlyChangesTargetedVersions() {
		// Old modified dates skip metadata generation on push and flag the Refs for regen
		var old = now.minus(1, ChronoUnit.DAYS);
		push("", "First", old.minusSeconds(10));
		push("", "Second", old);

		assertThat(backfill("", 1))
			.isEqualTo(1);
		assertThat(backfill("", 1))
			.isEqualTo(1);
		assertThat(backfill("", 1))
			.isZero();

		assertThat(version("", old.minusSeconds(10)).getMetadata().isObsolete())
			.isTrue();
		assertThat(version("", old).getMetadata().isObsolete())
			.isFalse();
	}

	void pushVote(Instant modified, String ...tags) {
		var vote = new Ref();
		vote.setUrl("tag:/+user/tester?url=" + URL);
		vote.setOrigin("");
		vote.setSources(new ArrayList<>(List.of(URL)));
		vote.setTags(new ArrayList<>(List.of(tags)));
		vote.setModified(modified);
		ingest.push("", vote, false, false);
	}

	@Test
	void testLatestResponseModifiedSkipsRetractedUserUrl() {
		push("", "Target", now.minusSeconds(20));
		pushVote(now.minusSeconds(10), "plugin/user/vote/up");
		var retracted = new Ref();
		retracted.setUrl("tag:/+user/tester?url=" + URL);
		retracted.setOrigin("");
		retracted.setModified(now);
		ingest.push("", retracted, false, false);

		assertThat(refRepository.latestResponseModified(URL, ""))
			.isNull();
	}

	@Test
	void testRegenSkipsOlderUserUrlVersions() {
		push("", "Target", now.minusSeconds(20));
		pushVote(now.minusSeconds(10), "plugin/user/vote/up");
		pushVote(now, "plugin/user/vote/down");

		var target = version("", now.minusSeconds(20));
		meta.ref("", target);

		assertThat(target.getMetadata().getPlugins())
			.containsEntry("plugin/user/vote/down", 1L)
			.doesNotContainKey("plugin/user/vote/up");
		assertThat(target.getMetadata().getRemotePlugins())
			.containsEntry("plugin/user/vote/down", 1L)
			.doesNotContainKey("plugin/user/vote/up");
		assertThat(target.getMetadata().getUserUrls())
			.doesNotContainKey("plugin/user/vote/up");
		assertThat(target.getMetadata().getUserUrls().get("plugin/user/vote/down"))
			.containsExactly("tag:/user/tester?url=" + URL);
	}

	@Test
	void testBackfillSkipsOlderUserUrlVersions() {
		// An old modified date skips metadata generation on push and flags the Ref for regen
		var old = now.minus(1, ChronoUnit.DAYS);
		push("", "Target", old);
		pushVote(now.minusSeconds(10), "plugin/user/vote/up");
		pushVote(now, "plugin/user/vote/down");

		assertThat(backfill("", 10))
			.isEqualTo(1);

		var target = version("", old);
		assertThat(target.getMetadata().getPlugins())
			.containsEntry("plugin/user/vote/down", 1L)
			.doesNotContainKey("plugin/user/vote/up");
		assertThat(target.getMetadata().getRemotePlugins())
			.containsEntry("plugin/user/vote/down", 1L)
			.doesNotContainKey("plugin/user/vote/up");
		assertThat(target.getMetadata().getUserUrls().get("plugin/user/vote/down"))
			.containsExactly("tag:/user/tester?url=" + URL);
	}

	void installPinned() {
		var plugin = new Plugin();
		plugin.setTag("plugin/pinned");
		plugin.setName("Pinned");
		plugin.setModified(now.minusSeconds(60));
		ingestPlugin.push(plugin);
		configCache.clearPluginCache();
	}

	@Test
	void testOlderPinnedVersionIsObsolete() {
		installPinned();
		push("", "Pinned", now.minusSeconds(20), "plugin/pinned");
		push("@other", "Other", now.minusSeconds(10));

		assertThat(version("", now.minusSeconds(20)).getMetadata().isObsolete())
			.isFalse();
		assertThat(version("@other", now.minusSeconds(10)).getMetadata().isObsolete())
			.isTrue();

		push("", "Unpinned", now);

		assertThat(version("", now).getMetadata().isObsolete())
			.isFalse();
		assertThat(version("", now.minusSeconds(20)).getMetadata().isObsolete())
			.isTrue();
		assertThat(version("@other", now.minusSeconds(10)).getMetadata().isObsolete())
			.isTrue();
	}

	@Test
	void testBackfillOlderPinnedVersionIsObsolete() {
		installPinned();
		// An old modified date skips metadata generation on push and flags the Ref for regen
		var old = now.minus(1, ChronoUnit.DAYS);
		push("", "Pinned", old.minusSeconds(20), "plugin/pinned");
		push("@other", "Other", old.minusSeconds(10));
		push("", "Unpinned", old);

		assertThat(backfill("", 10))
			.isEqualTo(3);

		assertThat(version("", old).getMetadata().isObsolete())
			.isFalse();
		assertThat(version("", old.minusSeconds(20)).getMetadata().isObsolete())
			.isTrue();
		assertThat(version("@other", old.minusSeconds(10)).getMetadata().isObsolete())
			.isTrue();
	}

	@Test
	void testBackfillIgnoresDeletedPinnedPlugin() {
		installPinned();
		ingestPlugin.delete("plugin/pinned");
		var old = now.minus(1, ChronoUnit.DAYS);
		push("", "Pinned", old.minusSeconds(10), "plugin/pinned");
		push("@other", "Other", old);

		assertThat(backfill("", 10))
			.isEqualTo(2);

		assertThat(version("@other", old).getMetadata().isObsolete())
			.isFalse();
		assertThat(version("", old.minusSeconds(10)).getMetadata().isObsolete())
			.isTrue();
	}

	@Test
	void testCreateExistingDeletorIsIdempotent() {
		ingestExt.create(ext("test/deleted", null, null));
		var deletor = ext("test/deleted", null, null);

		ingestExt.create(deletor);

		assertThat(extRepository.count())
			.isEqualTo(1);
		assertThat(deletor.getModified())
			.isEqualTo(extRepository.findOneByQualifiedTag("test/deleted").orElseThrow().getModified());
	}

	@Test
	void testCreateExistingRefFails() {
		push("", "First", now.minusSeconds(10));

		assertThatThrownBy(() -> ingest.create("", ref("", "Again", null)))
			.isInstanceOf(AlreadyExistsException.class);
	}

	@Test
	void testUpdateAppendsVersion() {
		push("", "First", now.minusSeconds(10));

		ingest.update("", ref("", "Second", now.minusSeconds(10)));

		assertThat(refRepository.count())
			.isEqualTo(2);
		assertThat(refRepository.findCurrent(URL, ""))
			.get()
			.extracting(Ref::getTitle)
			.isEqualTo("Second");
		assertThat(version("", now.minusSeconds(10)))
			.satisfies(r -> assertThat(r.getTitle()).isEqualTo("First"))
			.satisfies(r -> assertThat(r.getMetadata().isObsolete()).isTrue());
	}

	@Test
	void testUpdateResponseSameTagsMarksOlderObsolete() {
		push("", "First", now.minusSeconds(10), "public");

		ingest.updateResponse("", ref("", "Second", now.minusSeconds(10), "public"));

		assertThat(refRepository.count())
			.isEqualTo(2);
		assertThat(version("", now.minusSeconds(10)).getMetadata().isObsolete())
			.isTrue();
		assertThat(refRepository.findAll(RefFilter.builder().obsolete(false).build().spec()))
			.extracting(Ref::getTitle)
			.containsExactly("Second");
	}

	@Test
	void testFindAllCurrentIgnoresNewerCopyInOtherOrigin() {
		push("", "First", now.minusSeconds(20), "test");
		push("", "Second", now.minusSeconds(10), "test");
		push("@other", "Other", now, "test");
		var spec = RefFilter.builder().origin("").query("test").build().spec();

		assertThat(refRepository.findAllCurrent(spec))
			.extracting(Ref::getTitle)
			.containsExactly("Second");

		push("", "", now.plusSeconds(10), "test", "plugin/delete");

		assertThat(refRepository.findAllCurrent(spec))
			.isEmpty();
	}

	@Test
	void testUpdateObsoleteSkipsUnchangedVersions() {
		push("", "First", now.minusSeconds(20));
		push("", "Second", now.minusSeconds(10));
		push("", "Third", now);

		assertThat(refRepository.updateObsolete(URL, "", false))
			.isZero();
	}

	@Test
	void testResponseRefAfterDeleteCreatesLiveVersion() {
		var first = tagger.getResponseRef("+user/tester", "", URL);
		ingest.delete("", first.getUrl(), "");

		tagger.getResponseRef("+user/tester", "", URL);

		assertThat(refRepository.findCurrent(first.getUrl(), ""))
			.isPresent();
	}

	@Test
	void testTaggerUpsertsAfterDeleteCreateLiveVersions() {
		ingest.create("", ref("", "First", null));
		ingest.delete("", URL, "");
		tagger.internalResponse("plugin/test", "", URL, "first");
		var responseUrl = refRepository.findAll().stream()
			.map(Ref::getUrl)
			.filter(u -> !u.equals(URL))
			.findFirst().orElseThrow();
		ingest.delete("", responseUrl, "");

		tagger.tag(URL, "", "public");
		assertThat(tagger.internalResponse("plugin/test", "", URL, "second")).isTrue();

		assertThat(refRepository.findCurrent(URL, ""))
			.get()
			.satisfies(r -> assertThat(r.getTags()).contains("public"));
		assertThat(tagger.getInternalResponse("plugin/test", "", URL))
			.isEqualTo("second");
	}

	@Test
	void testPushedDescendantDeleteNoticeRefIsTombstone() {
		push("", "First", now.minusSeconds(20));
		push("", "", now.minusSeconds(10), "internal", "plugin/delete/reason");

		assertThat(refRepository.findCurrent(URL, ""))
			.isEmpty();
	}

	@Test
	void testBackupKeyAfterExpiry() {
		var key = backupService.getKey(null);
		ingest.delete("", "system:backup-key", "");

		var next = backupService.getKey(key);

		assertThat(next).isNotEqualTo(key);
		assertThat(backupService.unlock(next)).isTrue();
	}

	@Test
	void testUpdateStaleCursorFails() {
		push("", "First", now.minusSeconds(10));

		assertThatThrownBy(() -> ingest.update("", ref("", "Second", now.minusSeconds(20))))
			.isInstanceOf(ModifiedException.class);
		assertThat(refRepository.count())
			.isEqualTo(1);
	}

	@Test
	void testRefTombstoneThenNewVersion() {
		push("", "First", now.minusSeconds(20));
		push("", "", now.minusSeconds(10), "internal", "plugin/delete");
		push("", "Restored", now);

		assertThat(refRepository.count())
			.isEqualTo(3);
		assertThat(refRepository.findOneByUrlAndOrigin(URL, ""))
			.get()
			.satisfies(r -> assertThat(r.getTitle()).isEqualTo("Restored"))
			.satisfies(r -> assertThat(r.getMetadata().isObsolete()).isFalse());
		assertThat(version("", now.minusSeconds(10)).getMetadata().isObsolete())
			.isTrue();
		assertThat(version("", now.minusSeconds(20)).getMetadata().isObsolete())
			.isTrue();
	}

	@Test
	void testReplicationReturnsAllVersions() {
		push("", "Second", now.minusSeconds(10));
		push("", "Third", now);
		push("", "First", now.minusSeconds(20));

		assertThat(refRepository.getCursor(""))
			.isEqualTo(now);
		assertThat(refRepository.findAll(
				RefFilter.builder().origin("").modifiedAfter(now.minusSeconds(30)).build().spec(),
				PageRequest.of(0, 10, by(Ref_.MODIFIED))))
			.extracting(Ref::getTitle)
			.containsExactly("First", "Second", "Third");
		new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
			try (var stream = refRepository.streamAllByOriginOrderByModifiedDesc("")) {
				assertThat(stream.map(RefView::getTitle).toList())
					.containsExactly("Third", "Second", "First");
			}
		});
	}

	@Test
	void testExtKeepsPreviousVersions() {
		extRepository.save(ext("First", now.minusSeconds(10)));
		extRepository.save(ext("Second", now));

		assertThat(extRepository.count())
			.isEqualTo(2);
		assertThat(extRepository.findOneByQualifiedTag("test"))
			.get()
			.extracting(Ext::getName)
			.isEqualTo("Second");
	}

	@Test
	void testRemoteExtLookupReturnsNewestVersion() {
		var first = ext("test", now.minusSeconds(10), "First");
		first.setOrigin("@other");
		extRepository.save(first);
		var second = ext("test", now, "Second");
		second.setOrigin("@other");
		extRepository.save(second);
		extRepository.save(ext("test", now.plusSeconds(10), "Local"));

		assertThat(extRepository.findOneByQualifiedTag("test@other"))
			.get()
			.extracting(Ext::getName)
			.isEqualTo("Second");
		assertThat(extRepository.findOneByQualifiedTag("test@missing"))
			.isEmpty();
	}

	User user(String tag, Instant modified, String authorizedKeys) {
		var user = new User();
		user.setTag(tag);
		user.setAuthorizedKeys(authorizedKeys);
		user.setModified(modified);
		return user;
	}

	@Test
	void testAuthorizedKeysOnlyFromCurrentUsers() {
		userRepository.save(user("+user/alice", now.minusSeconds(10), "ssh-ed25519 OLD"));
		userRepository.save(user("+user/alice", now, "ssh-ed25519 NEW"));
		userRepository.save(user("+user/bob", now.minusSeconds(5), "ssh-ed25519 BOB"));
		userRepository.save(user("+user/bob", now.plusSeconds(5), null));

		var keys = new TunnelServer() {
			public void generateHostKey() {}
			public void generateConfig() {}
		}.authorizedKeys(List.of(""), userRepository);

		assertThat(keys)
			.contains("ssh-ed25519 NEW +user/alice")
			.doesNotContain("OLD")
			.doesNotContain("BOB");
	}

	@Test
	void testExtFindAllCurrentSkipsOlderAndDeletedVersions() {
		extRepository.save(ext("+user/alice", now.minusSeconds(10), "Old"));
		extRepository.save(ext("+user/alice", now, "New"));
		extRepository.save(ext("+user/bob", now.minusSeconds(5), "Bob"));
		extRepository.save(ext("+user/bob", now.plusSeconds(5), null));

		assertThat(extRepository.findAllCurrent(new TagQuery("+user/alice|+user/bob").spec()))
			.extracting(Ext::getName)
			.containsExactly("New");
	}

	@Test
	void testPluginLookupReturnsLatestVersion() {
		var first = new Plugin();
		first.setTag("plugin/test");
		first.setName("First");
		first.setModified(now.minusSeconds(10));
		pluginRepository.save(first);
		var second = new Plugin();
		second.setTag("plugin/test");
		second.setName("Second");
		second.setModified(now);
		pluginRepository.save(second);

		assertThat(pluginRepository.findByTagAndOrigin("plugin/test", ""))
			.get()
			.extracting(Plugin::getName)
			.isEqualTo("Second");

		var disabled = new Plugin();
		disabled.setTag("plugin/test");
		disabled.setConfig(new ObjectMapper().createObjectNode().put("disabled", true));
		disabled.setModified(now.plusSeconds(10));
		pluginRepository.save(disabled);

		assertThat(pluginRepository.findByTagAndOrigin("plugin/test", ""))
			.isEmpty();
	}

	@Test
	void testTemplateLookupReturnsLatestVersion() {
		var first = new Template();
		first.setTag("test");
		first.setName("First");
		first.setModified(now.minusSeconds(10));
		templateRepository.save(first);
		var second = new Template();
		second.setTag("test");
		second.setName("Second");
		second.setModified(now);
		templateRepository.save(second);

		assertThat(templateRepository.findByTemplateAndOrigin("test", ""))
			.get()
			.extracting(Template::getName)
			.isEqualTo("Second");
	}

	Ext ext(String tag, Instant modified, String name) {
		var ext = new Ext();
		ext.setTag(tag);
		ext.setName(name);
		ext.setModified(modified);
		return ext;
	}

	@Test
	void testExtCreateExistingFails() {
		ingestExt.push("", ext("test", now.minusSeconds(10), "First"), false, false);

		assertThatThrownBy(() -> ingestExt.create(ext("test", null, "Again")))
			.isInstanceOf(AlreadyExistsException.class);
	}

	@Test
	void testExtUpdateAppendsVersion() {
		ingestExt.push("", ext("test", now.minusSeconds(10), "First"), false, false);

		ingestExt.update(ext("test", now.minusSeconds(10), "Second"));

		assertThat(VersionKind.countTag(extRepository, "test", ""))
			.isEqualTo(2);
		assertThat(extRepository.findCurrent("test"))
			.get()
			.extracting(Ext::getName)
			.isEqualTo("Second");
	}

	@Test
	void testExtUpdateDeletedFails() {
		ingestExt.push("", ext("test", now.minusSeconds(10), "First"), false, false);
		ingestExt.delete("test");

		assertThatThrownBy(() -> ingestExt.update(ext("test", now.minusSeconds(10), "Second")))
			.isInstanceOf(NotFoundException.class);
	}

	@Test
	void testCreateDeletorForLiveTagFails() {
		ingestExt.push("", ext("test", now.minusSeconds(10), "First"), false, false);

		assertThatThrownBy(() -> ingestExt.create(ext("test/deleted", null, null)))
			.isInstanceOf(AlreadyExistsException.class);
	}

	// Generic scenarios run against every versioned type

	@ParameterizedTest(name = "{0}")
	@MethodSource("kinds")
	void testDeleteAppendsOneBlankVersion(VersionKind kind) {
		kind.push("", now.minusSeconds(20), "First");
		kind.push("", now.minusSeconds(10), "Second");

		kind.delete("");

		var versions = kind.versions("");
		assertThat(versions)
			.hasSize(3)
			.startsWith(now.minusSeconds(20), now.minusSeconds(10));
		assertThat(kind.latestTitle(""))
			.isEmpty();
		assertThat(kind.current(""))
			.isEmpty();
		assertThatThrownBy(() -> kind.get(""))
			.isInstanceOf(NotFoundException.class);
		kind.verifyDeleteNotice(messages, sent());
	}

	@Test
	void testDeleteMarksOlderRefVersionsObsolete() {
		push("", "First", now.minusSeconds(20));
		push("", "Second", now.minusSeconds(10));

		ingest.delete("", URL, "");

		assertThat(version("", now.minusSeconds(20)).getMetadata().isObsolete())
			.isTrue();
		assertThat(version("", now.minusSeconds(10)))
			.satisfies(r -> assertThat(r.getTitle()).isEqualTo("Second"))
			.satisfies(r -> assertThat(r.getMetadata().isObsolete()).isTrue());
		assertThat(refRepository.findOneByUrlAndOrigin(URL, ""))
			.get()
			.satisfies(r -> assertThat(Archive.isBlank(r)).isTrue())
			.satisfies(r -> assertThat(r.getMetadata().isObsolete()).isFalse());
	}

	@Test
	void testPushedDeleteNoticeRefIsTombstone() {
		push("", "First", now.minusSeconds(20));
		push("", "", now.minusSeconds(10), "internal", "plugin/delete");

		assertThat(refRepository.findCurrent(URL, ""))
			.isEmpty();

		ingest.delete("", URL, "");

		assertThat(refRepository.count())
			.isZero();
		verify(messages, notSent()).deleteRef(any());
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("kinds")
	void testRecreateAfterDeleteKeepsTombstone(VersionKind kind) {
		kind.push("", now.minusSeconds(10), "First");
		kind.delete("");

		kind.create("", "Restored");

		assertThat(kind.count(""))
			.isEqualTo(3);
		assertThat(kind.current(""))
			.isPresent();
		assertThat(kind.latestTitle(""))
			.contains("Restored");
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("kinds")
	void testDeleteTwicePrunes(VersionKind kind) {
		kind.push("", now.minusSeconds(30), "First");
		kind.pushDeleteNotice("", now.minusSeconds(20));
		kind.push("", now.minusSeconds(10), "Second");
		kind.delete("");
		kind.verifyDeleteNotice(messages, sent());
		clearInvocations(messages);

		kind.delete("");

		assertThat(kind.count(""))
			.isZero();
		assertThat(kind.countDeletor(""))
			.isZero();
		kind.verifyDeleteNotice(messages, notSent());
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("tagKinds")
	void testDeleteDeletorPrunes(VersionKind kind) {
		kind.push("", now.minusSeconds(20), "First");
		kind.pushDeleteNotice("", now.minusSeconds(10));

		kind.deleteDeletor("");

		assertThat(kind.count(""))
			.isZero();
		assertThat(kind.countDeletor(""))
			.isZero();
		kind.verifyDeleteNotice(messages, notSent());
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("kinds")
	void testPruneLeavesOtherOrigin(VersionKind kind) {
		kind.push("", now.minusSeconds(20), "Local");
		kind.push("@other", now.minusSeconds(10), "Other");
		kind.delete("");

		kind.delete("");

		assertThat(kind.count(""))
			.isZero();
		assertThat(kind.count("@other"))
			.isEqualTo(1);
		assertThat(kind.current("@other"))
			.isPresent();
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("kinds")
	void testPruneKeepsNewerThanStart(VersionKind kind) {
		kind.push("", now.minusSeconds(30), "First");
		kind.push("", now.minusSeconds(20), "Second");
		kind.pushBlank("", now.minusSeconds(5));
		kind.setClock(Clock.fixed(now.minusSeconds(15), ZoneOffset.UTC));

		kind.delete("");

		assertThat(kind.versions(""))
			.containsExactly(now.minusSeconds(5));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("kinds")
	void testDeleteMissingIsNoop(VersionKind kind) {
		kind.delete("");

		assertThat(kind.count(""))
			.isZero();
		assertThat(kind.countDeletor(""))
			.isZero();
		kind.verifyDeleteNotice(messages, notSent());
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("kinds")
	void testPushNeverRemovesRows(VersionKind kind) {
		kind.push("", now.minusSeconds(40), "First");
		kind.push("", now.minusSeconds(30), "Second");
		kind.pushBlank("", now.minusSeconds(20));
		kind.pushDeleteNotice("", now.minusSeconds(10));

		var expected = kind.hasDeletor() ? 3 : 4;
		assertThat(kind.count(""))
			.isEqualTo(expected);
		assertThat(kind.countDeletor(""))
			.isEqualTo(kind.hasDeletor() ? 1 : 0);

		kind.push("", now, "Third");

		assertThat(kind.count(""))
			.isEqualTo(expected + 1);
		assertThat(kind.current(""))
			.isPresent();
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("kinds")
	void testOlderTombstoneKeepsNewerCurrent(VersionKind kind) {
		kind.push("", now.minusSeconds(10), "Current");

		kind.pushBlank("", now.minusSeconds(20));
		kind.pushDeleteNotice("", now.minusSeconds(30));

		assertThat(kind.current(""))
			.isPresent();
		assertThat(kind.latestTitle(""))
			.contains("Current");
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("kinds")
	void testCreatedBlankIsDeleted(VersionKind kind) {
		// Documented limitation: an item created blank reads as deleted
		kind.createBlank("");

		assertThat(kind.count(""))
			.isEqualTo(1);
		assertThat(kind.current(""))
			.isEmpty();
		assertThatThrownBy(() -> kind.get(""))
			.isInstanceOf(NotFoundException.class);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("kinds")
	void testRepeatedPushUpdatesSameVersion(VersionKind kind) {
		kind.push("", now.minusSeconds(10), "First");
		kind.push("", now, "Second");
		kind.push("", now, "Second Edited");

		assertThat(kind.versions(""))
			.containsExactly(now.minusSeconds(10), now);
		assertThat(kind.latestTitle(""))
			.contains("Second Edited");
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("tagKinds")
	void testPageIncludesOlderVersions(VersionKind kind) {
		// Documented limitation: page and count include older and deleted versions
		kind.push("", now.minusSeconds(20), "First");
		kind.push("", now.minusSeconds(10), "Second");
		kind.delete("");

		assertThat(kind.pageCount())
			.isGreaterThanOrEqualTo(3);
	}

	@Test
	void testExtCountIncludesOlderVersions() {
		ingestExt.push("", ext("test", now.minusSeconds(20), "First"), false, false);
		ingestExt.push("", ext("test", now.minusSeconds(10), "Second"), false, false);
		ingestExt.delete("test");

		assertThat(extService.count(TagFilter.builder().build()))
			.isEqualTo(3);
	}

	@Test
	void testAuthUserLookupSkipsTombstone() {
		var user = new User();
		user.setTag("+user/auth");
		user.setRole("ROLE_ADMIN");
		user.setModified(now.minusSeconds(10));
		ingestUser.push(user);
		ingestUser.delete("+user/auth");
		configCache.clearUserCache();

		assertThat(configCache.getUser("+user/auth"))
			.isNull();
	}

	@Test
	void testPruningUserDeletorInvalidatesCachedUser() {
		var user = new User();
		user.setTag("+user/auth");
		user.setRole("ROLE_ADMIN");
		user.setModified(now.minusSeconds(10));
		ingestUser.push(user);
		var deletor = new User();
		deletor.setTag("+user/auth/deleted");
		deletor.setModified(now);
		ingestUser.push(deletor);

		assertThat(configCache.getUser("+user/auth"))
			.extracting(User::getRole)
			.isEqualTo("ROLE_ADMIN");

		ingestUser.delete("+user/auth/deleted");

		assertThat(configCache.getUser("+user/auth"))
			.isNull();
	}

	@Test
	void testPruningTemplateDeletorInvalidatesCachedTemplate() {
		var template = new Template();
		template.setTag("test");
		template.setName("Test");
		template.setModified(now.minusSeconds(10));
		ingestTemplate.push(template);
		var deletor = new Template();
		deletor.setTag("test/deleted");
		deletor.setModified(now);
		ingestTemplate.push(deletor);

		assertThat(configCache.getTemplate("test", ""))
			.get()
			.extracting(Template::getName)
			.isEqualTo("Test");
		clearInvocations(messages);

		ingestTemplate.delete("test/deleted");

		assertThat(configCache.getTemplate("test", ""))
			.isEmpty();
		verify(messages).invalidateTemplate("test");
		verify(messages, notSent()).deleteTemplate(any());
	}

	@Test
	void testAuthUserLookupUsesLatestVersion() {
		var older = new User();
		older.setTag("+user/auth");
		older.setRole("ROLE_ADMIN");
		older.setModified(now.minusSeconds(20));
		ingestUser.push(older);
		var newer = new User();
		newer.setTag("+user/auth");
		newer.setRole("ROLE_USER");
		newer.setModified(now.minusSeconds(10));
		ingestUser.push(newer);
		configCache.clearUserCache();

		assertThat(configCache.getUser("+user/auth"))
			.extracting(User::getRole)
			.isEqualTo("ROLE_USER");
	}

	@Test
	void testRefGetTombstoneNotFound() {
		push("", "First", now.minusSeconds(10));
		ingest.delete("", URL, "");

		assertThatThrownBy(() -> refService.get(URL, ""))
			.isInstanceOf(NotFoundException.class);
	}

	@Test
	void testConfigCachePluginSkipsTombstone() {
		var plugin = new Plugin();
		plugin.setTag("plugin/test");
		plugin.setName("Test");
		plugin.setConfig(new ObjectMapper().createObjectNode().put("value", 1));
		plugin.setModified(now.minusSeconds(10));
		ingestPlugin.push(plugin);
		ingestPlugin.delete("plugin/test");
		configCache.clearPluginCache();

		assertThat(configCache.getPlugin("plugin/test", ""))
			.isEmpty();
		assertThat(configCache.getPluginConfig("plugin/test", "", Object.class))
			.isEmpty();
	}

	@Test
	void testConfigCacheTemplateSkipsTombstone() {
		var template = new Template();
		template.setTag("test");
		template.setName("Test");
		template.setConfig(new ObjectMapper().createObjectNode().put("value", 1));
		template.setModified(now.minusSeconds(10));
		ingestTemplate.push(template);
		ingestTemplate.delete("test");
		configCache.clearTemplateCache();

		assertThat(configCache.getTemplate("test", ""))
			.isEmpty();
		assertThat(configCache.getTemplateConfig("test", "", Object.class))
			.isEmpty();
	}

	@Test
	void testServicePushBlankUserIsTombstone() {
		var user = new User();
		user.setTag("+user/blank");
		user.setRole("ROLE_USER");
		user.setPubKey("ssh-rsa AAAA".getBytes());
		user.setModified(now.minusSeconds(10));
		userService.push(user);
		var blank = new User();
		blank.setTag("+user/blank");
		blank.setModified(now);

		userService.push(blank);

		assertThat(VersionKind.countTag(userRepository, "+user/blank", ""))
			.isEqualTo(2);
		assertThat(userRepository.findCurrent("+user/blank"))
			.isEmpty();
	}

	@Test
	void testSetExternalIdAppendsVersion() {
		var user = new User();
		user.setTag("+user/ext");
		user.setRole("ROLE_USER");
		user.setModified(now.minusSeconds(10));
		ingestUser.push(user);

		configCache.setExternalId("+user/ext", "", "ext@example.com");

		assertThat(VersionKind.countTag(userRepository, "+user/ext", ""))
			.isEqualTo(2);
		assertThat(userRepository.findAll().stream().filter(u -> u.getModified().equals(now.minusSeconds(10))).findFirst())
			.get()
			.satisfies(u -> assertThat(u.hasExternalId()).isFalse());
		assertThat(userRepository.findCurrent("+user/ext"))
			.get()
			.satisfies(u -> assertThat(u.hasExternalId("ext@example.com")).isTrue())
			.extracting(User::getRole)
			.isEqualTo("ROLE_USER");
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("kinds")
	void testDeleteAndRecreateAfterFuturePush(VersionKind kind) {
		kind.push("", now.plusSeconds(60), "Future");

		kind.delete("");

		assertThat(kind.current(""))
			.isEmpty();

		kind.create("", "Restored");

		assertThat(kind.current(""))
			.isPresent();
		assertThat(kind.latestTitle(""))
			.contains("Restored");
		assertThat(kind.versions(""))
			.hasSize(3)
			.allSatisfy(m -> assertThat(m).isAfterOrEqualTo(now.plusSeconds(60)));
	}

	@Test
	void testUpdateAfterFuturePush() {
		push("", "Future", now.plusSeconds(60));

		ingest.update("", ref("", "Second", now.plusSeconds(60)));

		assertThat(refRepository.findCurrent(URL, ""))
			.get()
			.satisfies(r -> assertThat(r.getTitle()).isEqualTo("Second"))
			.satisfies(r -> assertThat(r.getModified()).isAfter(now.plusSeconds(60)));
	}

	@Test
	void testExtUpdateAfterFuturePush() {
		ingestExt.push("", ext("test", now.plusSeconds(60), "Future"), false, false);

		ingestExt.update(ext("test", now.plusSeconds(60), "Second"));

		assertThat(extRepository.findCurrent("test"))
			.get()
			.satisfies(e -> assertThat(e.getName()).isEqualTo("Second"))
			.satisfies(e -> assertThat(e.getModified()).isAfter(now.plusSeconds(60)));
	}

	@Test
	void testSilentAppendsVersion() {
		push("", "First", now.minusSeconds(10));
		var existing = refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow();
		existing.setTitle("Silent");

		ingest.silent("", existing);

		assertThat(refRepository.count())
			.isEqualTo(2);
		assertThat(version("", now.minusSeconds(10)).getTitle())
			.isEqualTo("First");
		assertThat(refRepository.findCurrent(URL, ""))
			.get()
			.satisfies(r -> assertThat(r.getTitle()).isEqualTo("Silent"))
			.satisfies(r -> assertThat(r.getModified()).isEqualTo(now.minusSeconds(10).plus(1, ChronoUnit.MICROS)));
	}

	ObjectNode json(String json) {
		try {
			return (ObjectNode) new ObjectMapper().readTree(json);
		} catch (JsonProcessingException e) {
			throw new RuntimeException(e);
		}
	}

	@Test
	void testTemplateSchemaUsesNewestVersion() {
		var template = new Template();
		template.setTag("foo");
		template.setName("Foo");
		template.setSchema(json("""
			{ "optionalProperties": { "x": { "type": "string" } } }"""));
		template.setDefaults(json("""
			{ "x": "default" }"""));
		template.setModified(now.minusSeconds(10));
		ingestTemplate.push(template);
		configCache.clearTemplateCache();

		assertThat(configCache.getSchemas("foo", ""))
			.hasSize(1);

		var blank = new Template();
		blank.setTag("foo");
		blank.setModified(now);
		ingestTemplate.push(blank);
		configCache.clearTemplateCache();

		assertThat(configCache.getSchemas("foo", ""))
			.isEmpty();
		assertThat(configCache.getDefaults("foo", ""))
			.isEmpty();
		var ext = ext("foo", null, "Foo");
		ext.setConfig(json("""
			{ "x": "a" }"""));
		assertThatThrownBy(() -> ingestExt.create(ext))
			.isInstanceOf(InvalidTemplateException.class)
			.hasFieldOrPropertyWithValue("reason", ValidationErrors.SCHEMALESS);
	}

	@Test
	void testOutOfOrderVoteDoesNotChangeSources() {
		push("", "Target", now.minusSeconds(20));
		pushVote(now, "plugin/user/vote/down");
		pushVote(now.minusSeconds(10), "plugin/user/vote/up");

		// Before any regen
		assertThat(version("", now.minusSeconds(20)).getMetadata())
			.satisfies(m -> assertThat(m.getPlugins())
				.containsEntry("plugin/user/vote/down", 1L)
				.doesNotContainKey("plugin/user/vote/up"))
			.satisfies(m -> assertThat(m.getUserUrls())
				.doesNotContainKey("plugin/user/vote/up"));
		assertThat(refRepository.findOneByUrlAndOrigin("tag:/+user/tester?url=" + URL, ""))
			.get()
			.satisfies(r -> assertThat(r.getTags()).containsExactly("plugin/user/vote/down", "_seal/user/tester"));
	}

	@Test
	void testRepeatedPushResetsIgnored() {
		ingest.push("", ref("", "First", now), false, false, true);

		assertThat(version("", now).getMetadata().isIgnored())
			.isTrue();

		ingest.push("", ref("", "First", now), false, false);

		assertThat(version("", now).getMetadata().isIgnored())
			.isFalse();

		ingest.push("", ref("", "First", now), false, false, true);

		assertThat(version("", now).getMetadata().isIgnored())
			.isTrue();
	}

	@Test
	void testNextModifiedReturnsMicros() {
		var nanos = now.plusNanos(1001);

		assertThat(Archive.nextModified(nanos, null))
			.isEqualTo(now.plusNanos(1000));
		assertThat(Archive.nextModified(nanos, now.minusSeconds(1)))
			.isEqualTo(now.plusNanos(1000));
	}

	@Test
	void testReturnedCursorMatchesStoredVersion() {
		VersionKind.clock(ingestExt, Clock.fixed(now.plusNanos(1001), ZoneOffset.UTC));
		var ext = ext("test", null, "First");
		ingestExt.create(ext);

		ingestExt.update(ext("test", ext.getModified(), "Second"));

		assertThat(extRepository.findCurrent("test"))
			.get()
			.extracting(Ext::getName)
			.isEqualTo("Second");
	}

	@Test
	void testEmptyExternalIsBlank() {
		var user = new User();
		user.setTag("+user/blank");

		user.setExternal(External.builder().build());
		assertThat(Archive.isBlank(user))
			.isTrue();
		user.setExternal(External.builder().ids(List.of()).build());
		assertThat(Archive.isBlank(user))
			.isTrue();
		user.setExternal(External.builder().ids(List.of("ext")).build());
		assertThat(Archive.isBlank(user))
			.isFalse();
	}

	@Test
	void testServicePushBlankUserWithEmptyExternalIsTombstone() {
		var user = new User();
		user.setTag("+user/blank");
		user.setRole("ROLE_USER");
		user.setPubKey("ssh-rsa AAAA".getBytes());
		user.setExternal(External.builder().ids(List.of("ext")).build());
		user.setModified(now.minusSeconds(10));
		userService.push(user);
		var blank = new User();
		blank.setTag("+user/blank");
		blank.setExternal(External.builder().ids(List.of()).build());
		blank.setModified(now);

		userService.push(blank);

		assertThat(userRepository.findCurrent("+user/blank"))
			.isEmpty();
	}

	@Test
	void testPruningPluginDeletorInvalidatesCachedPlugin() {
		var plugin = new Plugin();
		plugin.setTag("plugin/test");
		plugin.setName("Test");
		plugin.setModified(now.minusSeconds(10));
		ingestPlugin.push(plugin);
		var deletor = new Plugin();
		deletor.setTag("plugin/test/deleted");
		deletor.setModified(now);
		ingestPlugin.push(deletor);

		assertThat(configCache.getPlugin("plugin/test", ""))
			.isPresent();
		clearInvocations(messages);

		ingestPlugin.delete("plugin/test/deleted");

		assertThat(configCache.getPlugin("plugin/test", ""))
			.isEmpty();
		verify(messages).invalidatePlugin("plugin/test");
		verify(messages, notSent()).deletePlugin(any());
	}

	@Test
	void testTemplateInvalidationRefreshesRootListeners() {
		var calls = new AtomicInteger();
		configCache.rootUpdate(c -> calls.incrementAndGet());
		calls.set(0);

		messages.invalidateTemplate("_config/server");

		assertThat(calls.get())
			.isEqualTo(1);
	}

	Ref alias(String url, String title, Instant modified, String ...alternateUrls) {
		var ref = ref("", title, modified);
		ref.setUrl(url);
		ref.setAlternateUrls(new ArrayList<>(List.of(alternateUrls)));
		return ref;
	}

	@Test
	void testAlternateUrlUsesLatestVersion() {
		ingest.push("", alias(URL, "First", now.minusSeconds(20), "https://alias.example.com/"), false, false);
		ingest.push("", alias(URL, "Second", now.minusSeconds(10), "https://alias.example.com/"), false, false);

		assertThat(refService.get("https://alias.example.com/", ""))
			.extracting(RefDto::getTitle)
			.isEqualTo("Second");
	}

	@Test
	void testRemovedAlternateUrlNotFound() {
		ingest.push("", alias(URL, "First", now.minusSeconds(20), "https://alias.example.com/"), false, false);
		ingest.push("", alias(URL, "Second", now.minusSeconds(10)), false, false);

		assertThatThrownBy(() -> refService.get("https://alias.example.com/", ""))
			.isInstanceOf(NotFoundException.class);
	}

	@Test
	void testDeletedAlternateUrlNotFound() {
		ingest.push("", alias(URL, "First", now.minusSeconds(20), "https://alias.example.com/"), false, false);
		ingest.delete("", URL, "");

		assertThatThrownBy(() -> refService.get("https://alias.example.com/", ""))
			.isInstanceOf(NotFoundException.class);
	}

	@Test
	void testAlternateUrlCollisionFails() {
		ingest.push("", alias(URL, "First", now.minusSeconds(20), "https://alias.example.com/"), false, false);
		ingest.push("", alias("https://www.example.com/other", "Other", now.minusSeconds(10), "https://alias.example.com/"), false, false);

		assertThatThrownBy(() -> refService.get("https://alias.example.com/", ""))
			.isInstanceOf(IncorrectResultSizeDataAccessException.class);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("kinds")
	void testServiceDeleteTwicePrunes(VersionKind kind) {
		kind.push("", now.minusSeconds(30), "First");
		kind.pushDeleteNotice("", now.minusSeconds(20));
		kind.push("", now.minusSeconds(10), "Second");

		kind.serviceDelete("");

		assertThat(kind.current(""))
			.isEmpty();
		assertThat(kind.count(""))
			.isEqualTo(kind.hasDeletor() ? 3 : 4);
		kind.verifyDeleteNotice(messages, sent());
		clearInvocations(messages);

		kind.serviceDelete("");

		assertThat(kind.count(""))
			.isZero();
		assertThat(kind.countDeletor(""))
			.isZero();
		kind.verifyDeleteNotice(messages, notSent());
	}

	List<String> backupRefTitles(boolean tombstones) {
		var out = new ByteArrayOutputStream();
		new TransactionTemplate(transactionManager).executeWithoutResult(status ->
			invokeMethod((Object) getUltimateTargetObject(backup), "backupRepo", refRepository, "", null, tombstones, out, false));
		try {
			var titles = new ArrayList<String>();
			new ObjectMapper().readTree(out.toByteArray()).forEach(r -> titles.add(r.path("title").asText()));
			return titles;
		} catch (IOException e) {
			throw new RuntimeException(e);
		}
	}

	@Test
	void testBackupSkipsBlankVersionsWithoutTombstones() {
		push("", "First", now.minusSeconds(10));
		ingest.delete("", URL, "");

		assertThat(backupRefTitles(false))
			.containsExactly("First");
		assertThat(backupRefTitles(true))
			.hasSize(2);
	}

	@Test
	void testBackupIsOldestFirst() {
		push("", "Second", now);
		push("", "First", now.minusSeconds(10));

		assertThat(backupRefTitles(false))
			.containsExactly("First", "Second");
	}

	@Test
	void testDeferredPushesMarkOlderVersionsObsolete() {
		var old = now.minus(1, ChronoUnit.DAYS);
		push("", "Second", old);
		push("", "First", old.minusSeconds(10));
		push("", "Third", old.plusSeconds(10));

		assertThat(version("", old.minusSeconds(10)).getMetadata().isObsolete())
			.isTrue();
		assertThat(version("", old).getMetadata().isObsolete())
			.isTrue();
		assertThat(version("", old.plusSeconds(10)).getMetadata().isObsolete())
			.isFalse();
		assertThat(version("", old.plusSeconds(10)).getMetadata().isRegen())
			.isTrue();
	}

	@Test
	void testBackfillSkipsOlderDeferredUserUrlVersions() {
		var old = now.minus(1, ChronoUnit.DAYS);
		push("", "Target", old);
		pushVote(old.plusSeconds(10), "plugin/user/vote/up");
		pushVote(old.plusSeconds(20), "plugin/user/vote/down");

		backfill("", 10);

		var target = version("", old);
		assertThat(target.getMetadata().getPlugins())
			.containsEntry("plugin/user/vote/down", 1L)
			.doesNotContainKey("plugin/user/vote/up");
		assertThat(target.getMetadata().getRemotePlugins())
			.doesNotContainKey("plugin/user/vote/up");
		assertThat(target.getMetadata().getUserUrls())
			.doesNotContainKey("plugin/user/vote/up");
	}

	@Test
	void testPushKeepsReceivedRngTags() {
		push("", "Second", now, "plugin/rng", "+plugin/rng/second");
		push("", "First", now.minusSeconds(10), "plugin/rng", "+plugin/rng/first");

		assertThat(version("", now.minusSeconds(10)).getTags())
			.containsExactlyInAnyOrder("plugin/rng", "+plugin/rng/first", "_seal/user/tester");
	}

	@Test
	void testAlternateUrlSkipsDeletedRef() {
		ingest.push("", alias(URL, "Deleted", now.minusSeconds(20), "https://alias.example.com/"), false, false);
		var deleted = alias(URL, "Deleted", now.minusSeconds(15), "https://alias.example.com/");
		deleted.setTags(new ArrayList<>(List.of("plugin/delete")));
		ingest.push("", deleted, false, false);
		ingest.push("", alias("https://www.example.com/other", "Live", now.minusSeconds(10), "https://alias.example.com/"), false, false);

		assertThat(refService.get("https://alias.example.com/", ""))
			.extracting(RefDto::getTitle)
			.isEqualTo("Live");
	}

	@Test
	void testServicePushOlderUserKeepsReceivedExternal() {
		var current = new User();
		current.setTag("+user/alice");
		current.setName("Alice");
		current.setExternal(External.builder().ids(List.of("alice")).build());
		current.setModified(now);
		userService.push(current);
		var older = new User();
		older.setTag("+user/alice");
		older.setName("Alice");
		older.setModified(now.minusSeconds(10));
		userService.push(older);

		assertThat(userRepository.findAll().stream()
			.filter(u -> u.getModified().equals(now.minusSeconds(10)))
			.findFirst().orElseThrow().getExternal())
			.isNull();
	}

	@Test
	void testPushBlankExtSkipsTemplateDefaults() {
		var template = new Template();
		template.setTag("foo");
		template.setName("Foo");
		template.setSchema(json("""
			{ "optionalProperties": { "x": { "type": "string" } } }"""));
		template.setDefaults(json("""
			{ "x": "default" }"""));
		template.setModified(now.minusSeconds(30));
		ingestTemplate.push(template);
		configCache.clearTemplateCache();
		var live = ext("foo", now.minusSeconds(20), "Foo");
		extService.push(live);
		var blank = new Ext();
		blank.setTag("foo");
		blank.setModified(now.minusSeconds(10));
		extService.push(blank);

		assertThat(extRepository.findCurrent("foo"))
			.isEmpty();
	}

	@Test
	void testAllConfigsSkipsOlderVersions() {
		var mapper = new ObjectMapper();
		var older = ref("", "Older", now.minusSeconds(20), "+plugin/test");
		older.setPlugin("+plugin/test", mapper.createObjectNode().put("value", 1));
		ingest.push("", older, false, false);
		var newer = ref("", "Newer", now.minusSeconds(10), "+plugin/test");
		newer.setPlugin("+plugin/test", mapper.createObjectNode().put("value", 2));
		ingest.push("", newer, false, false);
		configCache.clearConfigCache();

		assertThat(configCache.getAllConfigs("", "+plugin/test", ObjectNode.class))
			.extracting(c -> c.get("value").asInt())
			.containsExactly(2);
	}

	@Test
	void testSchemasSkipTombstone() {
		var template = new Template();
		template.setTag("test");
		template.setSchema(new ObjectMapper().createObjectNode().put("type", "string"));
		template.setModified(now.minusSeconds(20));
		ingestTemplate.push(template);
		var tombstone = new Template();
		tombstone.setTag("test");
		tombstone.setSchema(new ObjectMapper().createObjectNode());
		tombstone.setModified(now.minusSeconds(10));
		ingestTemplate.push(tombstone);
		configCache.clearTemplateCache();

		assertThat(configCache.getSchemas("test", ""))
			.isEmpty();
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("kinds")
	void testPruneKeepsFutureVersions(VersionKind kind) {
		kind.push("", now.minusSeconds(10), "Past");
		kind.push("", now.plusSeconds(60), "Future");

		kind.delete("");
		kind.delete("");

		assertThat(kind.count(""))
			.isEqualTo(2);
		assertThat(kind.current(""))
			.isEmpty();
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("tagKinds")
	void testPruneDeletorKeepsFutureVersions(VersionKind kind) {
		kind.push("", now.minusSeconds(10), "Past");
		kind.push("", now.plusSeconds(60), "Future");
		kind.pushDeleteNotice("", now.plusSeconds(70));

		kind.deleteDeletor("");

		assertThat(kind.count(""))
			.isEqualTo(1);
		assertThat(kind.countDeletor(""))
			.isEqualTo(1);
	}

	@Test
	void testDeleteRetriesModifiedCollision() {
		push("", "First", now.minusSeconds(10));
		// An ignored Ref is excluded from getCursor, so a delete at the same instant collides on (modified, origin)
		var ignored = ref("", "Ignored", now);
		ignored.setUrl("https://www.example.com/ignored");
		ingest.push("", ignored, false, false, true);

		var ticks = new AtomicInteger();
		VersionKind.clock(ingest, new Clock() {
			@Override public ZoneId getZone() { return ZoneOffset.UTC; }
			@Override public Clock withZone(ZoneId zone) { return this; }
			@Override public Instant instant() { return now.plusMillis(ticks.getAndIncrement()); }
		});

		refService.delete(URL, "");

		assertThat(ticks.get())
			.isGreaterThan(1);
		assertThat(refRepository.findCurrent(URL, ""))
			.isEmpty();
	}

	@Test
	void testConcurrentExtServiceDeletesRetryModifiedCollision() throws Exception {
		int n = 4;
		for (int i = 0; i < n; i++) {
			ingestExt.push("", ext("test" + i, now.minusSeconds(10 + i), "Item " + i), false, false);
		}
		VersionKind.clock(ingestExt, Clock.fixed(now, ZoneOffset.UTC));

		var securityContext = SecurityContextHolder.getContext();
		var requestAttributes = RequestContextHolder.getRequestAttributes();
		var barrier = new CyclicBarrier(n);
		var pool = Executors.newFixedThreadPool(n);
		try {
			List<Future<?>> futures = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				var tag = "test" + i;
				futures.add(pool.submit(() -> {
					SecurityContextHolder.setContext(securityContext);
					RequestContextHolder.setRequestAttributes(requestAttributes);
					try {
						barrier.await();
						extService.delete(tag);
					} finally {
						RequestContextHolder.resetRequestAttributes();
						SecurityContextHolder.clearContext();
					}
					return null;
				}));
			}
			for (var future : futures) {
				future.get();
			}
		} finally {
			pool.shutdownNow();
		}

		for (int i = 0; i < n; i++) {
			assertThat(extRepository.findCurrent("test" + i))
				.isEmpty();
		}
	}

	int backfill(String origin, int batchSize) {
		return backfillRepository.backfillMetadata(origin, origin, configCache.getPlugin("plugin/pinned", origin).isPresent(), batchSize);
	}
}
