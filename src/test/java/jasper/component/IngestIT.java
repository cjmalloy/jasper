package jasper.component;

import jasper.IntegrationTest;
import jasper.component.channel.Cascade;
import jasper.component.dto.ComponentDtoMapper;
import jasper.domain.Metadata;
import jasper.domain.Plugin;
import jasper.domain.Ref;
import jasper.errors.AlreadyExistsException;
import jasper.errors.DuplicateModifiedDateException;
import jasper.errors.ModifiedException;
import jasper.repository.PluginRepository;
import jasper.repository.RefRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static jasper.repository.spec.RefSpec.isUrl;
import static java.time.temporal.ChronoUnit.MICROS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.util.AopTestUtils.getTargetObject;
import static org.springframework.test.util.ReflectionTestUtils.getField;
import static org.springframework.test.util.ReflectionTestUtils.setField;

@IntegrationTest
@ExtendWith(MockitoExtension.class)
public class IngestIT {

	@InjectMocks
	@Autowired
	Ingest ingest;

	@Autowired
	RefRepository refRepository;

	@Autowired
	ComponentDtoMapper mapper;

	@Autowired
	Cascade cascade;

	@Autowired
	Meta meta;

	@Autowired
	PluginRepository pluginRepository;

	@Autowired
	ConfigCache configCache;

	@Autowired
	IngestPlugin ingestPlugin;

	@Autowired
	PlatformTransactionManager transactionManager;

	static final String URL = "https://www.example.com/";
	static final String OTHER_URL = "https://www.example.com/other";

	@BeforeEach
	void init() {
		refRepository.deleteAll();
		pluginRepository.deleteAll();
		configCache.clearPluginCache();
	}

	@AfterEach
	void cleanup() {
		pluginRepository.deleteAll();
		configCache.clearPluginCache();
	}

	void installPinned() {
		var plugin = new Plugin();
		plugin.setTag("plugin/pinned");
		pluginRepository.save(plugin);
		configCache.clearPluginCache();
	}

	@Test
	void testPinnedNeverObsolete() throws InterruptedException {
		installPinned();
		var pinned = new Ref();
		pinned.setUrl(URL);
		pinned.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", pinned);

		TimeUnit.MILLISECONDS.sleep(1);

		var remote = new Ref();
		remote.setUrl(URL);
		remote.setOrigin("@remote");
		ingest.create("", remote);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isObsolete()).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isTrue();

		var regen = refRepository.findOneByUrlAndOrigin(URL, "").get();
		meta.regen("", regen);
		assertThat(regen.getMetadata().isObsolete()).isFalse();
		var regenRemote = refRepository.findOneByUrlAndOrigin(URL, "@remote").get();
		meta.regen("", regenRemote);
		assertThat(regenRemote.getMetadata().isObsolete()).isTrue();

		TimeUnit.MILLISECONDS.sleep(1);

		var remoteUpdate = new Ref();
		remoteUpdate.setUrl(URL);
		remoteUpdate.setOrigin("@remote");
		remoteUpdate.setTitle("Remote Updated");
		remoteUpdate.setModified(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getModified());
		ingest.update("", remoteUpdate);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isObsolete()).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isTrue();
	}

	@Test
	void testUnpinnedBecomesObsolete() throws InterruptedException {
		installPinned();
		var pinned = new Ref();
		pinned.setUrl(URL);
		pinned.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", pinned);

		TimeUnit.MILLISECONDS.sleep(1);

		var remote = new Ref();
		remote.setUrl(URL);
		remote.setOrigin("@remote");
		ingest.create("", remote);

		TimeUnit.MILLISECONDS.sleep(1);

		var unpin = new Ref();
		unpin.setUrl(URL);
		unpin.setModified(refRepository.findOneByUrlAndOrigin(URL, "").get().getModified());
		ingest.update("", unpin);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isObsolete()).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isTrue();

		TimeUnit.MILLISECONDS.sleep(1);

		var remoteUpdate = new Ref();
		remoteUpdate.setUrl(URL);
		remoteUpdate.setOrigin("@remote");
		remoteUpdate.setModified(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getModified());
		ingest.update("", remoteUpdate);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isObsolete()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isFalse();
	}

	@Test
	void testPinnedNotInstalled() throws InterruptedException {
		var pinned = new Ref();
		pinned.setUrl(URL);
		pinned.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", pinned);

		TimeUnit.MILLISECONDS.sleep(1);

		var remote = new Ref();
		remote.setUrl(URL);
		remote.setOrigin("@remote");
		ingest.create("", remote);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isObsolete()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isFalse();

		var regen = refRepository.findOneByUrlAndOrigin(URL, "").get();
		meta.regen("", regen);
		assertThat(regen.getMetadata().isObsolete()).isTrue();
	}

	@Test
	void testRemotePinnedBeatsNewerUnpinned() throws InterruptedException {
		installPinned();
		var pinned = new Ref();
		pinned.setUrl(URL);
		pinned.setOrigin("@remote");
		pinned.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", pinned);

		TimeUnit.MILLISECONDS.sleep(1);

		var local = new Ref();
		local.setUrl(URL);
		ingest.create("", local);

		TimeUnit.MILLISECONDS.sleep(1);

		var other = new Ref();
		other.setUrl(URL);
		other.setOrigin("@other");
		ingest.create("", other);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isObsolete()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@other").get().getMetadata().isObsolete()).isTrue();

		var regen = refRepository.findOneByUrlAndOrigin(URL, "@remote").get();
		meta.regen("", regen);
		assertThat(regen.getMetadata().isObsolete()).isFalse();
		var regenLocal = refRepository.findOneByUrlAndOrigin(URL, "").get();
		meta.regen("", regenLocal);
		assertThat(regenLocal.getMetadata().isObsolete()).isTrue();
	}

	@Test
	void testRootPinnedBeatsNewerRemotePinned() throws InterruptedException {
		installPinned();
		var local = new Ref();
		local.setUrl(URL);
		local.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", local);

		TimeUnit.MILLISECONDS.sleep(1);

		var remote = new Ref();
		remote.setUrl(URL);
		remote.setOrigin("@remote");
		remote.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", remote);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isObsolete()).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isTrue();

		var regen = refRepository.findOneByUrlAndOrigin(URL, "@remote").get();
		meta.regen("", regen);
		assertThat(regen.getMetadata().isObsolete()).isTrue();
	}

	@Test
	void testRemotePinnedNewestWins() throws InterruptedException {
		installPinned();
		var first = new Ref();
		first.setUrl(URL);
		first.setOrigin("@a");
		first.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", first);

		TimeUnit.MILLISECONDS.sleep(1);

		var second = new Ref();
		second.setUrl(URL);
		second.setOrigin("@b");
		second.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", second);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@a").get().getMetadata().isObsolete()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@b").get().getMetadata().isObsolete()).isFalse();
	}

	@Test
	void testRemotePinnedInSubOriginRoot() throws InterruptedException {
		var plugin = new Plugin();
		plugin.setTag("plugin/pinned");
		plugin.setOrigin("@a");
		pluginRepository.save(plugin);
		configCache.clearPluginCache();
		var root = new Ref();
		root.setUrl(URL);
		root.setOrigin("@a");
		root.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("@a", root);

		TimeUnit.MILLISECONDS.sleep(1);

		var remote = new Ref();
		remote.setUrl(URL);
		remote.setOrigin("@a.remote");
		remote.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("@a", remote);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@a").get().getMetadata().isObsolete()).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@a.remote").get().getMetadata().isObsolete()).isTrue();
	}

	void backfill() {
		for (var i = 0; i < 100; i++) {
			var ref = refRepository.getRefBackfill("").orElse(null);
			if (ref == null) return;
			meta.regen("", ref);
			meta.updateMetadata(ref, ref.getMetadata());
		}
	}

	@Test
	void testDeleteRootPinnedPromotesRemotePinned() throws InterruptedException {
		installPinned();
		var remote = new Ref();
		remote.setUrl(URL);
		remote.setOrigin("@remote");
		remote.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", remote);

		TimeUnit.MILLISECONDS.sleep(1);

		var root = new Ref();
		root.setUrl(URL);
		root.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", root);

		TimeUnit.MILLISECONDS.sleep(1);

		var other = new Ref();
		other.setUrl(URL);
		other.setOrigin("@other");
		ingest.create("", other);

		ingest.delete("", URL, "");

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@other").get().getMetadata().isObsolete()).isTrue();
	}

	@Test
	void testHiddenCopyDoesNotUpdateSources() throws InterruptedException {
		installPinned();
		createSources(OTHER_URL, OTHER_URL + "/b");
		var root = new Ref();
		root.setUrl(URL);
		root.setSources(new ArrayList<>(List.of(OTHER_URL)));
		root.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", root);

		TimeUnit.MILLISECONDS.sleep(1);

		var remote = new Ref();
		remote.setUrl(URL);
		remote.setOrigin("@remote");
		remote.setSources(new ArrayList<>(List.of(OTHER_URL + "/b")));
		ingest.create("", remote);

		assertThat(remote.getMetadata().isObsolete()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isTrue();
		assertThat(responses(OTHER_URL)).containsExactly(URL);
		assertThat(responses(OTHER_URL + "/b")).isNullOrEmpty();
	}

	@Test
	void testWinnerChangeRebuildsSources() throws InterruptedException {
		installPinned();
		createSources(OTHER_URL, OTHER_URL + "/b");
		var remote = new Ref();
		remote.setUrl(URL);
		remote.setOrigin("@remote");
		remote.setSources(new ArrayList<>(List.of(OTHER_URL + "/b")));
		remote.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", remote);

		assertThat(responses(OTHER_URL + "/b")).containsExactly(URL);

		TimeUnit.MILLISECONDS.sleep(1);

		var root = new Ref();
		root.setUrl(URL);
		root.setSources(new ArrayList<>(List.of(OTHER_URL)));
		root.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", root);

		assertThat(root.getMetadata().isObsolete()).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isTrue();
		assertThat(responses(OTHER_URL)).containsExactly(URL);
		assertThat(responses(OTHER_URL + "/b")).isNullOrEmpty();

		TimeUnit.MILLISECONDS.sleep(1);

		var unpin = new Ref();
		unpin.setUrl(URL);
		unpin.setSources(new ArrayList<>(List.of(OTHER_URL)));
		unpin.setModified(refRepository.findOneByUrlAndOrigin(URL, "").get().getModified());
		ingest.update("", unpin);

		assertThat(unpin.getMetadata().isObsolete()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isObsolete()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isFalse();
		assertThat(responses(OTHER_URL)).isNullOrEmpty();
		assertThat(responses(OTHER_URL + "/b")).containsExactly(URL);
	}

	@Test
	void testUpdateHiddenResponseStaysObsolete() throws InterruptedException {
		installPinned();
		var root = new Ref();
		root.setUrl(URL);
		root.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", root);

		TimeUnit.MILLISECONDS.sleep(1);

		var remote = new Ref();
		remote.setUrl(URL);
		remote.setOrigin("@remote");
		remote.setTags(new ArrayList<>(List.of("test")));
		ingest.create("", remote);

		TimeUnit.MILLISECONDS.sleep(1);

		var update = new Ref();
		update.setUrl(URL);
		update.setOrigin("@remote");
		update.setTitle("Updated");
		update.setTags(new ArrayList<>(List.of("test")));
		update.setModified(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getModified());
		ingest.updateResponse("", update);

		assertThat(update.getMetadata().isObsolete()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isObsolete()).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isTrue();
	}

	@Test
	void testInstallAndRemovePinnedReranksExisting() throws InterruptedException {
		var root = new Ref();
		root.setUrl(URL);
		root.setTags(new ArrayList<>(List.of("plugin/pinned")));
		ingest.create("", root);

		TimeUnit.MILLISECONDS.sleep(1);

		var remote = new Ref();
		remote.setUrl(URL);
		remote.setOrigin("@remote");
		ingest.create("", remote);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isObsolete()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isFalse();

		var plugin = new Plugin();
		plugin.setTag("plugin/pinned");
		ingestPlugin.create(plugin);
		configCache.clearPluginCache();

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isRegen()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isRegen()).isTrue();
		backfill();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isObsolete()).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isTrue();

		ingestPlugin.delete("plugin/pinned");
		configCache.clearPluginCache();

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isRegen()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isRegen()).isTrue();
		backfill();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isObsolete()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@remote").get().getMetadata().isObsolete()).isFalse();
	}

	@Test
	void testIngestRef() {
		var ref = new Ref();
		ref.setUrl(URL);

		ingest.create("", ref);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
	}

	@Test
	void testCreateRefWithoutResponsesHasNoNewResponseOrNewReaction() {
		var ref = new Ref();
		ref.setUrl(URL);

		ingest.create("", ref);

		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getMetadata().getNewResponse()).isNull();
		assertThat(fetched.getMetadata().getNewReaction()).isNull();
	}

	@Test
	void testCreateDuplicateRefFails() {
		var existing = new Ref();
		existing.setUrl(URL);
		refRepository.save(existing);
		var ref = new Ref();
		ref.setUrl(URL);

		assertThatThrownBy(() -> ingest.create("", ref))
			.isInstanceOf(AlreadyExistsException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
	}

	@Test
	void testDoubleIngestRefFails() {
		var ref1 = new Ref();
		ref1.setUrl(URL);
		ref1.setTitle("First");
		var ref2 = new Ref();
		ref2.setUrl(URL);
		ref2.setTitle("Second");

		ingest.ensureCreateUniqueModified(ref1);
		assertThatThrownBy(() -> ingest.ensureCreateUniqueModified(ref2))
			.isInstanceOf(AlreadyExistsException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
	}

	@Test
	void testUpdateRef() {
		var existing = new Ref();
		existing.setUrl(URL);
		existing.setTitle("First");
		refRepository.save(existing);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("Second");
		ref.setModified(existing.getModified());

		ingest.update("", ref);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("Second");
	}

	@Test
	void testDuplicateCreateModifiedFails() {
		var fixedClock = Clock.fixed(Instant.ofEpochSecond(1640000000), ZoneOffset.UTC);
		setField(ingest, "ensureUniqueModifiedClock", fixedClock);
		try {
			var ref1 = new Ref();
			ref1.setUrl(URL);
			ref1.setTitle("First");
			ingest.create("", ref1);
			var ref2 = new Ref();
			ref2.setUrl(OTHER_URL);
			ref2.setTitle("Second");

			assertThatThrownBy(() -> ingest.create("", ref2))
				.isInstanceOf(DuplicateModifiedDateException.class);

			assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
				.isTrue();
			var fetched1 = refRepository.findOneByUrlAndOrigin(URL, "").get();
			assertThat(fetched1.getTitle())
				.isEqualTo("First");
			assertThat(fetched1.getModified())
				.isEqualTo(Instant.now(fixedClock));
			assertThat(refRepository.existsByUrlAndOrigin(OTHER_URL, ""))
				.isFalse();
		} finally {
			setField(ingest, "ensureUniqueModifiedClock", Clock.systemUTC());
		}
	}

	@Test
	void testDuplicateUpdateModifiedFails() {
		var fixedClock = Clock.fixed(Instant.ofEpochSecond(1640000000), ZoneOffset.UTC);
		try {
			var ref1 = new Ref();
			ref1.setUrl(URL);
			ref1.setTitle("First");
			ingest.create("", ref1);
			setField(ingest, "ensureUniqueModifiedClock", fixedClock);
			var ref2 = new Ref();
			ref2.setUrl(OTHER_URL);
			ref2.setTitle("Second");
			ingest.create("", ref2);
			var update = new Ref();
			update.setUrl(URL);
			update.setTitle("Modified");
			update.setModified(ref1.getModified());

			assertThatThrownBy(() -> ingest.update("", update))
				.isInstanceOf(DuplicateModifiedDateException.class);

			assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
				.isTrue();
			var fetched1 = refRepository.findOneByUrlAndOrigin(URL, "").get();
			assertThat(fetched1.getTitle())
				.isEqualTo("First");
			var fetched2 = refRepository.findOneByUrlAndOrigin(OTHER_URL, "").get();
			assertThat(fetched2.getTitle())
				.isEqualTo("Second");
			assertThat(fetched2.getModified())
				.isEqualTo(Instant.now(fixedClock));
		} finally {
			setField(ingest, "ensureUniqueModifiedClock", Clock.systemUTC());
		}
	}

	@Test
	void testModifiedOptimisticLock() throws InterruptedException {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ingest.create("", ref);
		var update1 = new Ref();
		update1.setUrl(URL);
		update1.setTitle("M1");
		update1.setModified(ref.getModified());
		var update2 = new Ref();
		update2.setUrl(URL);
		update2.setTitle("M2");
		update2.setModified(ref.getModified());

		ingest.update("", update1);
		Thread.sleep(1);
		assertThatThrownBy(() -> ingest.update("", update2))
			.isInstanceOf(ModifiedException.class);
	}

	@Test
	void testConcurrentModifiedOptimisticLock() throws InterruptedException {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ingest.create("", ref);
		var update1 = new Ref();
		update1.setUrl(URL);
		update1.setTitle("M1");
		update1.setModified(ref.getModified());
		var update2 = new Ref();
		update2.setUrl(URL);
		update2.setTitle("M2");
		update2.setModified(ref.getModified());

		AtomicBoolean firstException = new AtomicBoolean(false);
		AtomicBoolean secondException = new AtomicBoolean(false);

		var thread1 = new Thread(() -> {
			try {
				ingest.update("", update1);
			} catch (ModifiedException t) {
				firstException.set(true);
			}
		});
		var thread2 = new Thread(() -> {
			try {
				ingest.update("", update2);
			} catch (ModifiedException t) {
				secondException.set(true);
			}
		});
		thread1.start();
		thread2.start();
		thread1.join();
		thread2.join();

		assertThat(firstException.get())
			.isNotEqualTo(secondException.get());
	}
	@Test
	void testSetObsoleteOnCreate() throws InterruptedException {
		var ref1 = new Ref();
		ref1.setUrl(URL);
		ref1.setOrigin("@origin1");
		ref1.setTitle("First");
		ingest.create("", ref1);
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "@origin1")).get().extracting(r -> r.getMetadata().isObsolete()).isNotEqualTo(true);

		TimeUnit.MILLISECONDS.sleep(1);

		var ref2 = new Ref();
		ref2.setUrl(URL);
		ref2.setOrigin("@origin2");
		ref2.setTitle("Second");
		ingest.create("", ref2);

		var fetched1 = refRepository.findOneByUrlAndOrigin(URL, "@origin1").get();
		var fetched2 = refRepository.findOneByUrlAndOrigin(URL, "@origin2").get();
		assertThat(fetched1.getMetadata().isObsolete()).isTrue();
		assertThat(fetched2.getMetadata().isObsolete()).isFalse();

		TimeUnit.MILLISECONDS.sleep(1);

		var ref3 = new Ref();
		ref3.setUrl(URL);
		ref3.setOrigin("@origin3");
		ref3.setTitle("Third");
		ingest.create("", ref3);

		fetched1 = refRepository.findOneByUrlAndOrigin(URL, "@origin1").get();
		fetched2 = refRepository.findOneByUrlAndOrigin(URL, "@origin2").get();
		var fetched3 = refRepository.findOneByUrlAndOrigin(URL, "@origin3").get();
		assertThat(fetched1.getMetadata().isObsolete()).isTrue();
		assertThat(fetched2.getMetadata().isObsolete()).isTrue();
		assertThat(fetched3.getMetadata().isObsolete()).isFalse();
	}

	@Test
	void testSetObsoleteOnUpdate() throws InterruptedException {
		var ref1 = new Ref();
		ref1.setUrl(URL);
		ref1.setOrigin("@origin1");
		ref1.setTitle("First");
		ingest.create("", ref1);

		TimeUnit.MILLISECONDS.sleep(1);

		var ref2 = new Ref();
		ref2.setUrl(URL);
		ref2.setOrigin("@origin2");
		ref2.setTitle("Second");
		ingest.create("", ref2);

		var fetched1 = refRepository.findOneByUrlAndOrigin(URL, "@origin1").get();
		var fetched2 = refRepository.findOneByUrlAndOrigin(URL, "@origin2").get();
		assertThat(fetched1.getMetadata().isObsolete()).isTrue();
		assertThat(fetched2.getMetadata().isObsolete()).isFalse();

		TimeUnit.MILLISECONDS.sleep(1);

		var update = new Ref();
		update.setUrl(URL);
		update.setOrigin("@origin1");
		update.setTitle("First Updated");
		update.setModified(fetched1.getModified());
		ingest.update("", update);

		var fetched1Updated = refRepository.findOneByUrlAndOrigin(URL, "@origin1").get();
		fetched2 = refRepository.findOneByUrlAndOrigin(URL, "@origin2").get();
		assertThat(fetched1Updated.getMetadata().isObsolete()).isFalse();
		assertThat(fetched2.getMetadata().isObsolete()).isTrue();
	}

	@Test
	void testSetObsoleteOnDelete() throws InterruptedException {
		var ref1 = new Ref();
		ref1.setUrl(URL);
		ref1.setOrigin("@origin1");
		ref1.setTitle("First");
		ingest.create("", ref1);

		TimeUnit.MILLISECONDS.sleep(1);

		var ref2 = new Ref();
		ref2.setUrl(URL);
		ref2.setOrigin("@origin2");
		ref2.setTitle("Second");
		ingest.create("", ref2);

		var fetched1 = refRepository.findOneByUrlAndOrigin(URL, "@origin1").get();
		var fetched2 = refRepository.findOneByUrlAndOrigin(URL, "@origin2").get();
		assertThat(fetched1.getMetadata().isObsolete()).isTrue();
		assertThat(fetched2.getMetadata().isObsolete()).isFalse();

		ingest.delete("", URL, "@origin2");

		assertThat(refRepository.existsByUrlAndOrigin(URL, "@origin2")).isFalse();
		fetched1 = refRepository.findOneByUrlAndOrigin(URL, "@origin1").get();
		assertThat(fetched1.getMetadata().isObsolete()).isFalse();
	}

	@Test
	void testPushNewerVersionOverwrites() {
		var now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
		var first = new Ref();
		first.setUrl(URL);
		first.setTitle("First");
		first.setModified(now.minusSeconds(10));
		ingest.push("", first, false, false);
		var second = new Ref();
		second.setUrl(URL);
		second.setTitle("Second");
		second.setModified(now);
		ingest.push("", second, false, false);

		assertThat(refRepository.count()).isEqualTo(1);
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle()).isEqualTo("Second");
		assertThat(fetched.getModified()).isEqualTo(now);
		assertThat(fetched.getMetadata().isObsolete()).isFalse();
	}

	@Test
	void testDeleteRemovesRef() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ingest.create("", ref);

		ingest.delete("", URL, "");

		assertThat(refRepository.count()).isZero();
	}

	@Test
	void testConcurrentUpdate_shouldResultInOneCurrentRef() {
		var refOriginA = new Ref();
		refOriginA.setUrl(URL);
		refOriginA.setOrigin("@a");
		refOriginA.setTitle("First");
		var refOriginB = new Ref();
		refOriginB.setUrl(URL);
		refOriginB.setOrigin("@b");
		refOriginB.setTitle("Second");
		refRepository.saveAll(List.of(refOriginA, refOriginB));

		// Simulate clock skew
		Instant timeA = Instant.now();
		Instant timeB = timeA.minus(100, ChronoUnit.MILLIS);

		var latestA = refRepository.findOneByUrlAndOrigin(refOriginA.getUrl(), refOriginA.getOrigin()).get();
		latestA.setComment("...move A...");
		setField(ingest, "ensureUniqueModifiedClock", Clock.fixed(timeA, ZoneOffset.UTC));
		try {
			ingest.update("", latestA);
		} finally {
			setField(ingest, "ensureUniqueModifiedClock", Clock.systemUTC());
		}

		Ref latestB = refRepository.findOneByUrlAndOrigin(refOriginB.getUrl(), refOriginB.getOrigin()).get();
		latestB.setComment("...move B...");
		setField(ingest, "ensureUniqueModifiedClock", Clock.fixed(timeB, ZoneOffset.UTC));
		try {
			ingest.update("", latestB);
		} finally {
			setField(ingest, "ensureUniqueModifiedClock", Clock.systemUTC());
		}

		List<Ref> allVersions = refRepository.findAll(isUrl(refOriginA.getUrl()));
		long activeRefs = allVersions.stream().filter(r -> r.getMetadata() == null || !r.getMetadata().isObsolete()).count();
		assertEquals(1, activeRefs, "There should be exactly one non-obsolete Ref after concurrent updates.");
	}

	@Test
	void testConcurrentUpdatePush_shouldResultInOneCurrentRef() {
		var refOriginA = new Ref();
		refOriginA.setUrl(URL);
		refOriginA.setOrigin("@a");
		refOriginA.setTitle("First");
		var refOriginB = new Ref();
		refOriginB.setUrl(URL);
		refOriginB.setOrigin("@b");
		refOriginB.setTitle("Second");
		refRepository.saveAll(List.of(refOriginA, refOriginB));

		// Simulate clock skew
		Instant timeA = Instant.now();
		Instant timeB = timeA.minus(100, ChronoUnit.MILLIS);

		var latestA = refRepository.findOneByUrlAndOrigin(refOriginA.getUrl(), refOriginA.getOrigin()).get();
		latestA.setComment("...move A...");
		setField(ingest, "ensureUniqueModifiedClock", Clock.fixed(timeA, ZoneOffset.UTC));
		try {
			ingest.update("", latestA);
		} finally {
			setField(ingest, "ensureUniqueModifiedClock", Clock.systemUTC());
		}

		Ref latestB = refRepository.findOneByUrlAndOrigin(refOriginB.getUrl(), refOriginB.getOrigin()).get();
		latestB.setComment("...move B...");
		latestB.setModified(timeB);
		ingest.push("", latestB, false, false);

		List<Ref> allVersions = refRepository.findAll(isUrl(refOriginA.getUrl()));
		long activeRefs = allVersions.stream().filter(r -> r.getMetadata() == null || !r.getMetadata().isObsolete()).count();
		assertEquals(1, activeRefs, "There should be exactly one non-obsolete Ref after concurrent updates.");
	}

	@Test
	void testCreateRefWithLongTag() {
		var tag = "_seal/user/" + "a".repeat(100);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of(tag)));

		ingest.create("", ref);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getTags()).contains(tag);
	}

	@Test
	void testCreateRefWithTooLongTag() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("_seal/user/" + "a".repeat(118))));

		assertThatThrownBy(() -> ingest.create("", ref));
	}

	@Test
	void testPushWithoutValidationAddsSystemSeal() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("public", "_seal/user/tester", "_seal/system/20200101t000000z")));
		var modified = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS);
		ref.setModified(modified);

		ingest.push("", ref, false, false);

		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getModified()).isEqualTo(modified);
		assertThat(fetched.getTags()).hasSize(3).startsWith("public", "_seal/user/tester");
		assertThat(fetched.getTags().get(2)).matches("_seal/system/\\d{8}t\\d{6}z").isNotEqualTo("_seal/system/20200101t000000z");
	}

	@Test
	void testConcurrentPushUpdate_shouldResultInOneCurrentRef() {
		var refOriginA = new Ref();
		refOriginA.setUrl(URL);
		refOriginA.setOrigin("@a");
		refOriginA.setTitle("First");
		var refOriginB = new Ref();
		refOriginB.setUrl(URL);
		refOriginB.setOrigin("@b");
		refOriginB.setTitle("Second");
		refRepository.saveAll(List.of(refOriginA, refOriginB));

		// Simulate clock skew
		Instant timeA = Instant.now();
		Instant timeB = timeA.minus(100, ChronoUnit.MILLIS);

		Ref latestA = refRepository.findOneByUrlAndOrigin(refOriginA.getUrl(), refOriginA.getOrigin()).get();
		latestA.setComment("...move A...");
		latestA.setModified(timeA);
		ingest.push("", latestA, false, false);

		Ref latestB = refRepository.findOneByUrlAndOrigin(refOriginB.getUrl(), refOriginB.getOrigin()).get();
		latestB.setComment("...move B...");
		setField(ingest, "ensureUniqueModifiedClock", Clock.fixed(timeB, ZoneOffset.UTC));
		try {
			ingest.update("", latestB);
		} finally {
			setField(ingest, "ensureUniqueModifiedClock", Clock.systemUTC());
		}

		List<Ref> allVersions = refRepository.findAll(isUrl(refOriginA.getUrl()));
		long activeRefs = allVersions.stream().filter(r -> r.getMetadata() == null || !r.getMetadata().isObsolete()).count();
		assertEquals(1, activeRefs, "There should be exactly one non-obsolete Ref after concurrent updates.");
	}

	@Test
	void testConcurrentPush_shouldResultInOneCurrentRef() {
		var refOriginA = new Ref();
		refOriginA.setUrl(URL);
		refOriginA.setOrigin("@a");
		refOriginA.setTitle("First");
		var refOriginB = new Ref();
		refOriginB.setUrl(URL);
		refOriginB.setOrigin("@b");
		refOriginB.setTitle("Second");
		refRepository.saveAll(List.of(refOriginA, refOriginB));

		// Simulate clock skew
		Instant timeA = Instant.now();
		Instant timeB = timeA.minus(100, ChronoUnit.MILLIS);

		Ref latestA = refRepository.findOneByUrlAndOrigin(refOriginA.getUrl(), refOriginA.getOrigin()).get();
		latestA.setComment("...move A...");
		latestA.setModified(timeA);
		ingest.push("", latestA, false, false);

		Ref latestB = refRepository.findOneByUrlAndOrigin(refOriginB.getUrl(), refOriginB.getOrigin()).get();
		latestB.setComment("...move B...");
		latestB.setModified(timeB);
		ingest.push("", latestB, false, false);

		List<Ref> allVersions = refRepository.findAll(isUrl(refOriginA.getUrl()));
		long activeRefs = allVersions.stream().filter(r -> r.getMetadata() == null || !r.getMetadata().isObsolete()).count();
		assertEquals(1, activeRefs, "There should be exactly one non-obsolete Ref after concurrent updates.");
	}

	@Test
	void testUpdateResponse() {
		var existing = new Ref();
		existing.setUrl(URL);
		existing.setTitle("First");
		refRepository.save(existing);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("Second");
		ref.setModified(existing.getModified());

		ingest.updateResponse("", ref);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("Second");
	}

	@Test
	void testUpdateResponseWithTags() {
		var existing = new Ref();
		existing.setUrl(URL);
		existing.setTitle("First");
		existing.setTags(List.of("test/tag"));
		refRepository.save(existing);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("Second");
		ref.setTags(List.of("test/tag", "another/tag"));
		ref.setModified(existing.getModified());

		ingest.updateResponse("", ref);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("Second");
		assertThat(fetched.getTags())
			.contains("test/tag", "another/tag");
		assertThat(fetched.getMetadata())
			.isNotNull();
		assertThat(fetched.getMetadata().getExpandedTags())
			.isNotNull();
	}

	@Test
	void testUpdateResponseWithSameTagsSetsSourceNewReaction() {
		var source = new Ref();
		source.setUrl(OTHER_URL);
		source.setTitle("Source");
		source.setMetadata(Metadata.builder()
			.modified("2026-01-01T00:00:00Z")
			.responses(new ArrayList<>(List.of(URL)))
			.build());
		refRepository.save(source);
		var existing = new Ref();
		existing.setUrl(URL);
		existing.setTitle("First");
		existing.setSources(List.of(OTHER_URL));
		existing.setTags(List.of("test/tag"));
		refRepository.save(existing);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("Second");
		ref.setSources(List.of(OTHER_URL));
		ref.setTags(List.of("test/tag"));
		ref.setModified(existing.getModified());

		ingest.updateResponse("", ref);

		var fetched = refRepository.findOneByUrlAndOrigin(OTHER_URL, "").get();
		assertThat(fetched.getMetadata().getNewReaction())
			.isNotNull();
		assertThat(fetched.getMetadata().getNewResponse())
			.isNotNull();
		assertThat(fetched.getMetadata().getResponses())
			.containsExactly(URL);
	}

	@Test
	void testUpdateResponseWithSameTagsCascadesNewReaction() {
		for (var url : List.of(URL + "a", URL + "b", URL + "c")) {
			var source = new Ref();
			source.setUrl(url);
			source.setTitle("Source");
			source.setMetadata(Metadata.builder()
				.modified("2026-01-01T00:00:00Z")
				.responses(new ArrayList<>(List.of(URL)))
				.build());
			refRepository.save(source);
		}
		var existing = new Ref();
		existing.setUrl(URL);
		existing.setTitle("First");
		existing.setSources(List.of(URL + "a", URL + "b", URL + "c"));
		existing.setTags(List.of("test/tag"));
		existing.setCreated(Instant.now().minusSeconds(60));
		refRepository.save(existing);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("Second");
		ref.setSources(List.of(URL + "a", URL + "b", URL + "c"));
		ref.setTags(List.of("test/tag"));
		ref.setModified(existing.getModified());

		ingest.updateResponse("", ref);

		assertThat(ref.getMetadata().isCascade()).isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getMetadata().isCascade()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL + "c", "").get().getMetadata().getNewReaction())
			.isNull();

		cascade.cascadeRef("", fetched);

		var third = refRepository.findOneByUrlAndOrigin(URL + "c", "").get();
		assertThat(third.getMetadata().getNewReaction())
			.isNotNull();
		assertThat(Instant.parse(third.getMetadata().getNewResponse()))
			.isCloseTo(fetched.getCreated(), within(1, MICROS));
		assertThat(third.getMetadata().getResponses())
			.containsExactly(URL);
	}

	@Test
	void testUpdateResponseWithSameTagsAndFewSourcesDoesNotCascade() {
		createSources(URL + "a", URL + "b");
		var existing = new Ref();
		existing.setUrl(URL);
		existing.setTitle("First");
		existing.setSources(List.of(URL + "a", URL + "b"));
		existing.setTags(List.of("test/tag"));
		refRepository.save(existing);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("Second");
		ref.setSources(List.of(URL + "a", URL + "b"));
		ref.setTags(List.of("test/tag"));
		ref.setModified(existing.getModified());

		ingest.updateResponse("", ref);

		assertThat(ref.getMetadata().isCascade()).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isCascade()).isFalse();
	}

	@Test
	void testUpdateResponseThrowsNotFoundExceptionWhenRefDoesNotExist() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("Test");

		assertThatThrownBy(() -> ingest.updateResponse("", ref))
			.hasMessageContaining("Ref");
	}

	@Test
	void testUpdateResponseWithRngPlugin() {
		var existing = new Ref();
		existing.setUrl(URL);
		existing.setTitle("First");
		existing.setTags(new ArrayList<>(List.of("plugin/rng", "+plugin/rng/uuid1")));
		refRepository.save(existing);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("Second");
		ref.setTags(new ArrayList<>(List.of("plugin/rng")));
		ref.setModified(existing.getModified());

		ingest.updateResponse("", ref);

		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTags())
			.contains("+plugin/rng/uuid1");
	}

	Ref captureUpdateRef(Runnable action) {
		Ingest target = getTargetObject(ingest);
		var messages = (Messages) getField(target, "messages");
		var mockMessages = mock(Messages.class);
		setField(target, "messages", mockMessages);
		try {
			action.run();
			var captor = ArgumentCaptor.forClass(Ref.class);
			verify(mockMessages).updateRef(captor.capture(), any());
			return captor.getValue();
		} finally {
			setField(target, "messages", messages);
		}
	}

	void createSources(String... urls) {
		for (var url : urls) {
			var source = new Ref();
			source.setUrl(url);
			ingest.create("", source);
		}
	}

	List<String> responses(String url) {
		return refRepository.findOneByUrlAndOrigin(url, "").get().getMetadata().getResponses();
	}

	@Test
	void testCreateRefWithManySourcesSyncsAllSources() {
		createSources(URL + "a", URL + "b", URL + "c");
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setSources(List.of(URL + "a", URL + "b", URL + "c"));

		var sent = captureUpdateRef(() -> ingest.create("", ref));

		assertThat(sent.getMetadata().isCascade()).isFalse();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isCascade()).isFalse();
		assertThat(responses(URL + "a")).containsExactly(URL);
		assertThat(responses(URL + "b")).containsExactly(URL);
		assertThat(responses(URL + "c")).containsExactly(URL);
	}

	@Test
	void testUpdateRefWithManySourcesDefersToCascade() {
		createSources(URL + "a", URL + "b", URL + "c");
		var ref = new Ref();
		ref.setUrl(URL);
		ingest.create("", ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setSources(List.of(URL + "a", URL + "b", URL + "c"));
		update.setModified(refRepository.findOneByUrlAndOrigin(URL, "").get().getModified());

		ingest.update("", update);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isCascade()).isTrue();
		assertThat(responses(URL + "a")).containsExactly(URL);
		assertThat(responses(URL + "b")).containsExactly(URL);
		assertThat(responses(URL + "c")).isNullOrEmpty();
	}

	@Test
	void testUpdateRefSyncSourcesUpdatesAllSources() {
		createSources(URL + "a", URL + "b", URL + "c", URL + "d", URL + "e");
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setSources(List.of(URL + "a", URL + "b", URL + "c", URL + "d"));
		ingest.create("", ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setSources(List.of(URL + "a", URL + "b", URL + "e"));
		update.setModified(refRepository.findOneByUrlAndOrigin(URL, "").get().getModified());

		ingest.update("", update, true);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getMetadata().isCascade()).isFalse();
		assertThat(responses(URL + "a")).containsExactly(URL);
		assertThat(responses(URL + "b")).containsExactly(URL);
		assertThat(responses(URL + "c")).isNullOrEmpty();
		assertThat(responses(URL + "d")).isNullOrEmpty();
		assertThat(responses(URL + "e")).containsExactly(URL);
	}

	@Test
	void testUpdateFlaggedRefSendsCascadeFlag() {
		var existing = new Ref();
		existing.setUrl(URL);
		existing.setSources(List.of(URL + "a"));
		existing.setMetadata(Metadata.builder().cascade(true).build());
		refRepository.save(existing);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("Second");
		ref.setSources(List.of(URL + "a"));
		ref.setModified(existing.getModified());

		var sent = captureUpdateRef(() -> ingest.update("", ref));

		assertThat(sent.getMetadata().isCascade()).isTrue();
		assertThat(mapper.domainToDto(sent).getMetadata().isCascade()).isTrue();
	}

	@Test
	void testUpdateNotifiesRemovedTags() {
		var existing = new Ref();
		existing.setUrl(URL);
		existing.setTags(new ArrayList<>(List.of("+plugin/oembed", "public")));
		ingest.create("", existing);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("public")));
		ref.setModified(existing.getModified());
		Ingest target = getTargetObject(ingest);
		var messages = getField(target, "messages");
		var mockMessages = mock(Messages.class);
		setField(target, "messages", mockMessages);
		try {
			ingest.update("", ref);

			verify(mockMessages).updateRef(eq(ref), argThat(e -> e.getTags().contains("+plugin/oembed")));
		} finally {
			setField(target, "messages", messages);
		}
	}

	@Test
	void testPushNotifiesRemovedTags() {
		var existing = new Ref();
		existing.setUrl(URL);
		existing.setTags(new ArrayList<>(List.of("+plugin/oembed", "public")));
		ingest.create("", existing);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("public")));
		Ingest target = getTargetObject(ingest);
		var messages = getField(target, "messages");
		var mockMessages = mock(Messages.class);
		setField(target, "messages", mockMessages);
		try {
			ingest.push("", ref, false, false);

			verify(mockMessages).updateRef(eq(ref), argThat(e -> e.getTags().contains("+plugin/oembed")));
		} finally {
			setField(target, "messages", messages);
		}
	}

	@Test
	void testDeleteNoticeSentAfterCommit() {
		var ref = new Ref();
		ref.setUrl(URL);
		ingest.create("", ref);
		Ingest target = getTargetObject(ingest);
		var messages = getField(target, "messages");
		var mockMessages = mock(Messages.class);
		setField(target, "messages", mockMessages);
		try {
			new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
				ingest.delete("", URL, "");
				verify(mockMessages, never()).deleteRef(any());
			});
			verify(mockMessages).deleteRef(argThat(r -> r.getUrl().equals(URL)));
		} finally {
			setField(target, "messages", messages);
		}
		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isFalse();
	}

	@Test
	void testDeleteNoticeNotSentOnRollback() {
		var ref = new Ref();
		ref.setUrl(URL);
		ingest.create("", ref);
		Ingest target = getTargetObject(ingest);
		var messages = getField(target, "messages");
		var mockMessages = mock(Messages.class);
		setField(target, "messages", mockMessages);
		try {
			new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
				ingest.delete("", URL, "");
				status.setRollbackOnly();
			});
			verify(mockMessages, never()).deleteRef(any());
		} finally {
			setField(target, "messages", messages);
		}
		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
	}

}
