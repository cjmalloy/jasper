package jasper.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jasper.DisabledOnSqlite;
import jasper.IntegrationTest;
import jasper.component.ConfigCache;
import jasper.domain.Metadata;
import jasper.domain.Plugin;
import jasper.domain.Ref;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
public class BackfillRepositoryIT {

	@Autowired
	RefRepository refRepository;

	@Autowired
	PluginRepository pluginRepository;

	@Autowired
	BackfillRepository backfillRepository;

	@Autowired
	ConfigCache configCache;

	@Autowired
	TransactionTemplate transactionTemplate;

	@PersistenceContext
	EntityManager em;

	@BeforeEach
	void init() {
		refRepository.deleteAllInBatch();
		pluginRepository.deleteAllInBatch();
		configCache.clearPluginCache();
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_BackfillsNullMetadata() {
		var plugin = new Plugin();
		plugin.setTag("plugin/comment");
		plugin.setOrigin("");
		pluginRepository.save(plugin);

		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("");
		parent.setTags(List.of("public"));
		parent.setMetadata(null);
		refRepository.save(parent);

		var response = new Ref();
		response.setUrl("http://example.com/response");
		response.setOrigin("");
		response.setSources(List.of("http://example.com/parent"));
		response.setTags(List.of("public"));
		response.setMetadata(Metadata.builder()
			.expandedTags(List.of("public"))
			.build());
		refRepository.save(response);

		int updated = backfillRepository.backfillMetadata("", "", 10);

		assertThat(updated).isGreaterThanOrEqualTo(1);

		var metadataJson = (String) em.createNativeQuery(
			"SELECT metadata FROM ref WHERE url = :url AND origin = :origin")
			.setParameter("url", parent.getUrl())
			.setParameter("origin", parent.getOrigin())
			.getSingleResult();
		assertThat(metadataJson).isNotNull();
		assertThat(metadataJson).contains("\"modified\"");
		assertThat(metadataJson).contains("\"obsolete\"");
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_BackfillsRegenFlag() {
		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("");
		parent.setMetadata(Metadata.builder().regen(true).build());
		refRepository.save(parent);

		int updated = backfillRepository.backfillMetadata("", "", 10);

		assertThat(updated).isEqualTo(1);
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_BlankNewResponseAndNewReactionUseCreated() {
		var created = Instant.parse("2025-03-04T05:06:07.123456Z");
		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("");
		parent.setCreated(created);
		parent.setMetadata(null);
		refRepository.save(parent);
		var kept = new Ref();
		kept.setUrl("http://example.com/kept");
		kept.setOrigin("");
		kept.setMetadata(Metadata.builder()
			.regen(true)
			.newResponse("2026-01-02T00:00:00Z")
			.newReaction("2026-01-03T00:00:00Z")
			.build());
		refRepository.save(kept);

		backfillRepository.backfillMetadata("", "", 10);

		var metadata = refRepository.findOneByUrlAndOrigin(parent.getUrl(), "").orElseThrow().getMetadata();
		assertThat(metadata.getNewResponse()).isEqualTo(Metadata.timestamp(created));
		assertThat(metadata.getNewReaction()).isEqualTo(Metadata.timestamp(created));
		var keptMetadata = refRepository.findOneByUrlAndOrigin(kept.getUrl(), "").orElseThrow().getMetadata();
		assertThat(keptMetadata.getNewResponse()).isEqualTo("2026-01-02T00:00:00Z");
		assertThat(keptMetadata.getNewReaction()).isEqualTo("2026-01-03T00:00:00Z");
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_BlankNewResponseAndNewReactionUseLatestResponse() {
		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("");
		parent.setCreated(Instant.parse("2025-01-01T00:00:00Z"));
		parent.setMetadata(null);
		refRepository.save(parent);
		var response = new Ref();
		response.setUrl("http://example.com/response");
		response.setOrigin("");
		response.setSources(List.of(parent.getUrl()));
		response.setCreated(Instant.parse("2025-02-01T00:00:00.123456Z"));
		response.setMetadata(Metadata.builder().build());
		refRepository.save(response);
		var vote = new Ref();
		vote.setUrl("tag:/+user/tester?url=" + parent.getUrl());
		vote.setOrigin("");
		vote.setSources(List.of(parent.getUrl()));
		vote.setCreated(Instant.parse("2025-03-01T00:00:00Z"));
		refRepository.save(vote);
		var voteModified = refRepository.findOneByUrlAndOrigin(vote.getUrl(), "").orElseThrow().getModified();

		backfillRepository.backfillMetadata("", "", 10);

		var metadata = refRepository.findOneByUrlAndOrigin(parent.getUrl(), "").orElseThrow().getMetadata();
		assertThat(metadata.getNewResponse()).isEqualTo(Metadata.timestamp(Instant.parse("2025-02-01T00:00:00.123456Z")));
		assertThat(metadata.getNewReaction()).isEqualTo(Metadata.timestamp(voteModified));
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_RespectsOriginFilter() {
		var ref1 = new Ref();
		ref1.setUrl("http://example.com/ref1");
		ref1.setOrigin("@test");
		ref1.setMetadata(null);
		refRepository.save(ref1);

		var ref2 = new Ref();
		ref2.setUrl("http://example.com/ref2");
		ref2.setOrigin("@other");
		ref2.setMetadata(null);
		refRepository.save(ref2);

		int updated = backfillRepository.backfillMetadata("@test", "@test", 10);

		assertThat(updated).isEqualTo(1);
	}

	@Test
	void testBackfillMetadata_ReturnsZeroWhenNothingToBackfill() {
		var ref = new Ref();
		ref.setUrl("http://example.com/ref");
		ref.setOrigin("");
		ref.setMetadata(Metadata.builder().build());
		refRepository.save(ref);

		int updated = backfillRepository.backfillMetadata("", "", 10);

		assertThat(updated).isEqualTo(0);
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_IgnoresObsoleteResponses() {
		var plugin = new Plugin();
		plugin.setTag("plugin/comment");
		plugin.setOrigin("");
		pluginRepository.save(plugin);

		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("");
		parent.setMetadata(null);
		refRepository.save(parent);

		var obsolete = new Ref();
		obsolete.setUrl("http://example.com/response");
		obsolete.setOrigin("@other");
		obsolete.setSources(List.of("http://example.com/parent"));
		obsolete.setTags(List.of("plugin/comment"));
		obsolete.setMetadata(Metadata.builder()
			.expandedTags(List.of("plugin/comment", "plugin"))
			.obsolete(true)
			.build());
		refRepository.save(obsolete);

		var response = new Ref();
		response.setUrl("http://example.com/response");
		response.setOrigin("");
		response.setSources(List.of("http://example.com/parent"));
		response.setTags(List.of("plugin/comment"));
		response.setMetadata(Metadata.builder()
			.expandedTags(List.of("plugin/comment", "plugin"))
			.build());
		refRepository.save(response);

		backfillRepository.backfillMetadata("", "", 10);

		var counts = (Object[]) em.createNativeQuery("""
			SELECT
				COALESCE(jsonb_array_length(metadata->'responses'), 0) + COALESCE(jsonb_array_length(metadata->'internalResponses'), 0),
				metadata->>'obsolete'
			FROM ref WHERE url = :url AND origin = :origin""")
			.setParameter("url", parent.getUrl())
			.setParameter("origin", parent.getOrigin())
			.getSingleResult();
		assertThat(((Number) counts[0]).intValue()).isEqualTo(1);
		assertThat(counts[1]).isEqualTo("false");
		var loaded = refRepository.findOneByUrlAndOrigin(parent.getUrl(), parent.getOrigin()).get();
		assertThat(loaded.getMetadata().getPlugins()).containsEntry("plugin/comment", 1L);
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_UserUrlsNeverObsolete() {
		var plugin = new Plugin();
		plugin.setTag("+plugin/user/run");
		plugin.setOrigin("");
		pluginRepository.save(plugin);

		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("");
		parent.setMetadata(null);
		refRepository.save(parent);

		for (var origin : List.of("", "@other")) {
			var userUrl = new Ref();
			userUrl.setUrl("tag:/user/tester?url=http://example.com/parent");
			userUrl.setOrigin(origin);
			userUrl.setSources(List.of("http://example.com/parent"));
			userUrl.setTags(List.of("+plugin/user/run"));
			userUrl.setMetadata(Metadata.builder()
				.expandedTags(List.of("+plugin/user/run", "+plugin/user", "+plugin"))
				.obsolete(origin.isEmpty())
				.build());
			refRepository.save(userUrl);
		}

		backfillRepository.backfillMetadata("", "", 10);

		var loaded = refRepository.findOneByUrlAndOrigin(parent.getUrl(), parent.getOrigin()).get();
		assertThat(loaded.getMetadata().getPlugins()).containsEntry("+plugin/user/run", 1L);
		assertThat(loaded.getMetadata().getRemotePlugins()).containsEntry("+plugin/user/run", 2L);
		assertThat(loaded.getMetadata().getUserUrls())
			.containsEntry("+plugin/user/run", List.of("tag:/user/tester?url=http://example.com/parent"))
			.containsEntry("+plugin/user", List.of("tag:/user/tester?url=http://example.com/parent"));
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_UserUrlsQualifiedWithRootOrigin() {
		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("@test");
		parent.setMetadata(null);
		refRepository.save(parent);

		for (var origin : List.of("@test", "@test.other")) {
			var userUrl = new Ref();
			userUrl.setUrl("tag:/user/tester?url=http://example.com/parent");
			userUrl.setOrigin(origin);
			userUrl.setSources(List.of("http://example.com/parent"));
			userUrl.setTags(List.of("+plugin/user/run"));
			userUrl.setMetadata(Metadata.builder()
				.expandedTags(List.of("+plugin/user/run", "+plugin/user", "+plugin"))
				.build());
			refRepository.save(userUrl);
		}

		var response = new Ref();
		response.setUrl("http://example.com/response");
		response.setOrigin("@test");
		response.setSources(List.of("http://example.com/parent"));
		response.setTags(List.of("+plugin/user/run"));
		response.setMetadata(Metadata.builder()
			.expandedTags(List.of("+plugin/user/run", "+plugin/user", "+plugin"))
			.build());
		refRepository.save(response);

		backfillRepository.backfillMetadata("@test", "@test", 10);

		var loaded = refRepository.findOneByUrlAndOrigin(parent.getUrl(), parent.getOrigin()).get();
		assertThat(loaded.getMetadata().getUserUrls().get("+plugin/user/run"))
			.containsExactlyInAnyOrder(
				"tag:/user/tester@test?url=http://example.com/parent",
				"http://example.com/response@test");
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_SubOriginUsesRootOrigin() {
		var root = new Ref();
		root.setUrl("http://example.com/parent");
		root.setOrigin("@a");
		root.setModified(Instant.now());
		root.setMetadata(Metadata.builder().regen(true).build());
		refRepository.save(root);

		var sub = new Ref();
		sub.setUrl("http://example.com/parent");
		sub.setOrigin("@a.b");
		sub.setModified(Instant.now().minusSeconds(60));
		sub.setMetadata(Metadata.builder().regen(true).build());
		refRepository.save(sub);

		backfillRepository.backfillMetadata("@a", "@a.b", 10);

		assertThat(refRepository.findOneByUrlAndOrigin(sub.getUrl(), "@a.b").get().getMetadata().isObsolete()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(root.getUrl(), "@a").get().getMetadata().isRegen()).isTrue();
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_NormalizesProtectedUserTag() {
		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("@a");
		parent.setMetadata(Metadata.builder().regen(true).build());
		refRepository.save(parent);

		var userUrl = new Ref();
		userUrl.setUrl("tag:/+user/tester?url=http://example.com/parent");
		userUrl.setOrigin("@a");
		userUrl.setSources(List.of("http://example.com/parent"));
		userUrl.setTags(List.of("+plugin/user/run"));
		refRepository.save(userUrl);

		backfillRepository.backfillMetadata("@a", "@a", 10);

		var loaded = refRepository.findOneByUrlAndOrigin(parent.getUrl(), parent.getOrigin()).get();
		assertThat(loaded.getMetadata().getUserUrls().get("+plugin/user/run"))
			.containsExactly("tag:/user/tester@a?url=http://example.com/parent");
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_KeepsUserUrlsFromOtherOrigins() {
		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("@a");
		parent.setMetadata(Metadata.builder()
			.regen(true)
			.userUrls(Map.of("+plugin/user/run", List.of(
				"tag:/user/tester@a?url=http://example.com/parent",
				"tag:/user/deleted?url=http://example.com/parent")))
			.build());
		refRepository.save(parent);

		var userUrl = new Ref();
		userUrl.setUrl("tag:/user/tester?url=http://example.com/parent");
		userUrl.setOrigin("");
		userUrl.setSources(List.of("http://example.com/parent"));
		userUrl.setTags(List.of("+plugin/user/run"));
		userUrl.setMetadata(Metadata.builder()
			.expandedTags(List.of("+plugin/user/run", "+plugin/user", "+plugin"))
			.build());
		refRepository.save(userUrl);

		backfillRepository.backfillMetadata("", "", 10);

		var loaded = refRepository.findOneByUrlAndOrigin(parent.getUrl(), parent.getOrigin()).get();
		assertThat(loaded.getMetadata().getUserUrls().get("+plugin/user/run"))
			.containsExactlyInAnyOrder(
				"tag:/user/tester?url=http://example.com/parent",
				"tag:/user/tester@a?url=http://example.com/parent");
		assertThat(loaded.getMetadata().getUserUrls().get("+plugin/user"))
			.containsExactly("tag:/user/tester?url=http://example.com/parent");
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_UserUrlWithoutMetadata() {
		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("");
		parent.setMetadata(null);
		refRepository.save(parent);

		var userUrl = new Ref();
		userUrl.setUrl("tag:/user/tester?url=http://example.com/parent");
		userUrl.setOrigin("");
		userUrl.setSources(List.of("http://example.com/parent"));
		userUrl.setTags(List.of("+plugin/user/run"));
		userUrl.setMetadata(null);
		refRepository.save(userUrl);

		backfillRepository.backfillMetadata("", "", 10);

		var loaded = refRepository.findOneByUrlAndOrigin(parent.getUrl(), parent.getOrigin()).get();
		assertThat(loaded.getMetadata().getPlugins()).containsEntry("+plugin/user/run", 1L);
		assertThat(loaded.getMetadata().getRemotePlugins()).containsEntry("+plugin/user/run", 1L);
		assertThat(loaded.getMetadata().getUserUrls()).containsEntry("+plugin/user/run", List.of("tag:/user/tester?url=http://example.com/parent"));
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_ObsoleteNonUserTagUrlNotCounted() {
		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("");
		parent.setMetadata(null);
		refRepository.save(parent);

		for (var origin : List.of("", "@other")) {
			var response = new Ref();
			response.setUrl("tag:/news?url=http://example.com/parent");
			response.setOrigin(origin);
			response.setSources(List.of("http://example.com/parent"));
			response.setTags(List.of("plugin/comment"));
			response.setMetadata(Metadata.builder()
				.expandedTags(List.of("plugin/comment", "plugin"))
				.obsolete(origin.isEmpty())
				.build());
			refRepository.save(response);
		}

		backfillRepository.backfillMetadata("", "", 10);

		var loaded = refRepository.findOneByUrlAndOrigin(parent.getUrl(), parent.getOrigin()).get();
		assertThat(loaded.getMetadata().getPlugins()).isNullOrEmpty();
		assertThat(loaded.getMetadata().getRemotePlugins()).containsEntry("plugin/comment", 1L);
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_LocalPlugins() {
		var plugin = new Plugin();
		plugin.setTag("plugin/comment");
		plugin.setOrigin("");
		pluginRepository.save(plugin);

		var remoteOnly = new Ref();
		remoteOnly.setUrl("http://example.com/remoteOnly");
		remoteOnly.setOrigin("");
		remoteOnly.setMetadata(null);
		refRepository.save(remoteOnly);

		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("");
		parent.setMetadata(null);
		refRepository.save(parent);

		var remote = new Ref();
		remote.setUrl("http://example.com/remote");
		remote.setOrigin("@other");
		remote.setSources(List.of("http://example.com/parent", "http://example.com/remoteOnly"));
		remote.setTags(List.of("plugin/comment"));
		remote.setMetadata(Metadata.builder()
			.expandedTags(List.of("plugin/comment", "plugin"))
			.build());
		refRepository.save(remote);

		var local = new Ref();
		local.setUrl("http://example.com/local");
		local.setOrigin("");
		local.setSources(List.of("http://example.com/parent"));
		local.setTags(List.of("plugin/comment"));
		local.setMetadata(Metadata.builder()
			.expandedTags(List.of("plugin/comment", "plugin"))
			.build());
		refRepository.save(local);

		backfillRepository.backfillMetadata("", "", 10);

		var loaded = refRepository.findOneByUrlAndOrigin(remoteOnly.getUrl(), remoteOnly.getOrigin()).get();
		assertThat(loaded.getMetadata().getPlugins()).isNullOrEmpty();
		assertThat(loaded.getMetadata().getRemotePlugins()).containsEntry("plugin/comment", 1L);
		assertThat(loaded.hasPluginResponse("plugin/comment")).isFalse();

		loaded = refRepository.findOneByUrlAndOrigin(parent.getUrl(), parent.getOrigin()).get();
		assertThat(loaded.getMetadata().getPlugins()).containsEntry("plugin/comment", 1L);
		assertThat(loaded.getMetadata().getRemotePlugins()).containsEntry("plugin/comment", 2L);
		assertThat(loaded.hasPluginResponse("plugin/comment")).isTrue();
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_AssumesUnbackfilledResponsesObsolete() {
		var plugin = new Plugin();
		plugin.setTag("plugin/comment");
		plugin.setOrigin("");
		pluginRepository.save(plugin);

		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("");
		parent.setMetadata(null);
		refRepository.save(parent);

		var obsolete = new Ref();
		obsolete.setUrl("http://example.com/response");
		obsolete.setOrigin("");
		obsolete.setSources(List.of("http://example.com/parent"));
		obsolete.setTags(List.of("plugin/comment"));
		obsolete.setModified(Instant.now().minusSeconds(60));
		obsolete.setMetadata(null);
		refRepository.save(obsolete);

		var response = new Ref();
		response.setUrl("http://example.com/response");
		response.setOrigin("@other");
		response.setSources(List.of("http://example.com/parent"));
		response.setTags(List.of("plugin/comment"));
		response.setModified(Instant.now());
		response.setMetadata(Metadata.builder()
			.expandedTags(List.of("plugin/comment", "plugin"))
			.build());
		refRepository.save(response);

		while (backfillRepository.backfillMetadata("", "", 1) > 0);

		assertParentCounts(parent, 1, 1);
		var obsoleteFlag = em.createNativeQuery("""
			SELECT metadata->>'obsolete' FROM ref WHERE url = :url AND origin = :origin""")
			.setParameter("url", obsolete.getUrl())
			.setParameter("origin", obsolete.getOrigin())
			.getSingleResult();
		assertThat(obsoleteFlag).isEqualTo("true");
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_PinnedRank() {
		var plugin = new Plugin();
		plugin.setTag("plugin/pinned");
		plugin.setOrigin("");
		pluginRepository.save(plugin);

		var pinned = new Ref();
		pinned.setUrl("http://example.com/pinned");
		pinned.setOrigin("");
		pinned.setTags(List.of("plugin/pinned"));
		pinned.setModified(Instant.now().minusSeconds(60));
		pinned.setMetadata(null);
		refRepository.save(pinned);
		var newer = new Ref();
		newer.setUrl("http://example.com/pinned");
		newer.setOrigin("@other");
		newer.setModified(Instant.now());
		newer.setMetadata(null);
		refRepository.save(newer);

		var remotePinned = new Ref();
		remotePinned.setUrl("http://example.com/remote");
		remotePinned.setOrigin("@other");
		remotePinned.setTags(List.of("plugin/pinned"));
		remotePinned.setModified(Instant.now().minusSeconds(60));
		remotePinned.setMetadata(null);
		refRepository.save(remotePinned);
		var local = new Ref();
		local.setUrl("http://example.com/remote");
		local.setOrigin("");
		local.setModified(Instant.now().plusSeconds(1));
		local.setMetadata(null);
		refRepository.save(local);

		var both = new Ref();
		both.setUrl("http://example.com/both");
		both.setOrigin("");
		both.setTags(List.of("plugin/pinned"));
		both.setModified(Instant.now().minusSeconds(60));
		both.setMetadata(null);
		refRepository.save(both);
		var bothRemote = new Ref();
		bothRemote.setUrl("http://example.com/both");
		bothRemote.setOrigin("@other");
		bothRemote.setTags(List.of("plugin/pinned"));
		bothRemote.setModified(Instant.now().plusSeconds(2));
		bothRemote.setMetadata(null);
		refRepository.save(bothRemote);

		while (backfillRepository.backfillMetadata("", "", 10) > 0);

		assertThat(obsoleteFlag(pinned)).isEqualTo("false");
		assertThat(obsoleteFlag(newer)).isEqualTo("true");
		assertThat(obsoleteFlag(remotePinned)).isEqualTo("false");
		assertThat(obsoleteFlag(local)).isEqualTo("true");
		assertThat(obsoleteFlag(both)).isEqualTo("false");
		assertThat(obsoleteFlag(bothRemote)).isEqualTo("true");
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_PinnedNotInstalled() {
		var pinned = new Ref();
		pinned.setUrl("http://example.com/pinned");
		pinned.setOrigin("");
		pinned.setTags(List.of("plugin/pinned"));
		pinned.setModified(Instant.now().minusSeconds(60));
		pinned.setMetadata(null);
		refRepository.save(pinned);
		var newer = new Ref();
		newer.setUrl("http://example.com/pinned");
		newer.setOrigin("@other");
		newer.setModified(Instant.now());
		newer.setMetadata(null);
		refRepository.save(newer);

		while (backfillRepository.backfillMetadata("", "", 10) > 0);

		assertThat(obsoleteFlag(pinned)).isEqualTo("true");
		assertThat(obsoleteFlag(newer)).isEqualTo("false");
	}

	private Object obsoleteFlag(Ref ref) {
		return em.createNativeQuery("""
			SELECT metadata->>'obsolete' FROM ref WHERE url = :url AND origin = :origin""")
			.setParameter("url", ref.getUrl())
			.setParameter("origin", ref.getOrigin())
			.getSingleResult();
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_AssumesLegacyObsoleteCountObsolete() {
		var plugin = new Plugin();
		plugin.setTag("plugin/comment");
		plugin.setOrigin("");
		pluginRepository.save(plugin);

		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("");
		parent.setMetadata(null);
		refRepository.save(parent);

		var obsolete = new Ref();
		obsolete.setUrl("http://example.com/response");
		obsolete.setOrigin("");
		obsolete.setSources(List.of("http://example.com/parent"));
		obsolete.setTags(List.of("plugin/comment"));
		obsolete.setModified(Instant.now().minusSeconds(60));
		obsolete.setMetadata(Metadata.builder()
			.expandedTags(List.of("plugin/comment", "plugin"))
			.build());
		refRepository.save(obsolete);
		transactionTemplate.executeWithoutResult(status -> em.createNativeQuery("""
			UPDATE ref SET metadata = jsonb_set(metadata, '{obsolete}', to_jsonb(1))
			WHERE url = :url AND origin = :origin""")
			.setParameter("url", obsolete.getUrl())
			.setParameter("origin", obsolete.getOrigin())
			.executeUpdate());

		var response = new Ref();
		response.setUrl("http://example.com/response");
		response.setOrigin("@other");
		response.setSources(List.of("http://example.com/parent"));
		response.setTags(List.of("plugin/comment"));
		response.setModified(Instant.now());
		response.setMetadata(Metadata.builder()
			.expandedTags(List.of("plugin/comment", "plugin"))
			.build());
		refRepository.save(response);

		while (backfillRepository.backfillMetadata("", "", 10) > 0);

		assertParentCounts(parent, 1, 1);
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_IgnoresResponsesOutsideOrigin() {
		var plugin = new Plugin();
		plugin.setTag("plugin/comment");
		plugin.setOrigin("@test");
		pluginRepository.save(plugin);

		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("@test");
		parent.setMetadata(null);
		refRepository.save(parent);

		var other = new Ref();
		other.setUrl("http://example.com/other");
		other.setOrigin("@other");
		other.setSources(List.of("http://example.com/parent"));
		other.setTags(List.of("plugin/comment"));
		other.setMetadata(Metadata.builder()
			.expandedTags(List.of("plugin/comment", "plugin"))
			.build());
		refRepository.save(other);

		var response = new Ref();
		response.setUrl("http://example.com/response");
		response.setOrigin("@test");
		response.setSources(List.of("http://example.com/parent"));
		response.setTags(List.of("plugin/comment"));
		response.setMetadata(Metadata.builder()
			.expandedTags(List.of("plugin/comment", "plugin"))
			.build());
		refRepository.save(response);

		backfillRepository.backfillMetadata("@test", "@test", 10);

		assertParentCounts(parent, 1, 1);
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_EmptyPluginTable() {
		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("");
		parent.setMetadata(null);
		refRepository.save(parent);

		for (var origin : List.of("", "@other")) {
			var response = new Ref();
			response.setUrl("http://example.com/response");
			response.setOrigin(origin);
			response.setSources(List.of("http://example.com/parent"));
			response.setTags(List.of("plugin/comment"));
			response.setMetadata(Metadata.builder()
				.expandedTags(List.of("plugin/comment", "plugin"))
				.build());
			refRepository.save(response);
		}

		backfillRepository.backfillMetadata("", "", 10);

		var loaded = refRepository.findOneByUrlAndOrigin(parent.getUrl(), parent.getOrigin()).get();
		assertThat(loaded.getMetadata().getPlugins()).containsEntry("plugin/comment", 1L);
		assertThat(loaded.getMetadata().getRemotePlugins()).containsEntry("plugin/comment", 2L);
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_CascadesRefsWithSources() {
		var parent = new Ref();
		parent.setUrl("http://example.com/parent");
		parent.setOrigin("");
		parent.setMetadata(null);
		refRepository.save(parent);

		var response = new Ref();
		response.setUrl("http://example.com/response");
		response.setOrigin("");
		response.setSources(List.of("http://example.com/parent"));
		response.setMetadata(null);
		refRepository.save(response);

		assertThat(backfillRepository.backfillMetadata("", "", 10)).isEqualTo(2);

		assertThat(cascade(parent)).isNull();
		assertThat(cascade(response)).isEqualTo("true");
		assertThat(refRepository.findOneByUrlAndOrigin(response.getUrl(), response.getOrigin()).get().getMetadata().isCascade()).isTrue();
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_PreservesIgnored() {
		var ignored = new Ref();
		ignored.setUrl("http://example.com/ignored");
		ignored.setOrigin("");
		ignored.setMetadata(Metadata.builder().regen(true).ignored(true).build());
		refRepository.save(ignored);

		var normal = new Ref();
		normal.setUrl("http://example.com/normal");
		normal.setOrigin("");
		normal.setMetadata(Metadata.builder().regen(true).build());
		refRepository.save(normal);

		assertThat(backfillRepository.backfillMetadata("", "", 10)).isEqualTo(2);

		assertThat(refRepository.findOneByUrlAndOrigin(ignored.getUrl(), ignored.getOrigin()).get().getMetadata().isIgnored()).isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(normal.getUrl(), normal.getOrigin()).get().getMetadata().isIgnored()).isFalse();
	}

	private Object cascade(Ref ref) {
		return em.createNativeQuery("""
			SELECT metadata->>'cascade' FROM ref WHERE url = :url AND origin = :origin""")
			.setParameter("url", ref.getUrl())
			.setParameter("origin", ref.getOrigin())
			.getSingleResult();
	}

	private void assertParentCounts(Ref parent, int responses, int comments) {
		var count = (Number) em.createNativeQuery("""
			SELECT COALESCE(jsonb_array_length(metadata->'responses'), 0) + COALESCE(jsonb_array_length(metadata->'internalResponses'), 0)
			FROM ref WHERE url = :url AND origin = :origin""")
			.setParameter("url", parent.getUrl())
			.setParameter("origin", parent.getOrigin())
			.getSingleResult();
		assertThat(count.intValue()).isEqualTo(responses);
		var loaded = refRepository.findOneByUrlAndOrigin(parent.getUrl(), parent.getOrigin()).get();
		var pluginCount = loaded.getMetadata().getRemotePlugins() == null ? 0 : loaded.getMetadata().getRemotePlugins().getOrDefault("plugin/comment", 0L).intValue();
		assertThat(pluginCount).isEqualTo(comments);
	}

	@Test
	@DisabledOnSqlite
	void testBackfillMetadata_ExpandsTags() {
		var ref = new Ref();
		ref.setUrl("http://example.com/secret");
		ref.setOrigin("@city");
		ref.setTags(List.of("+plugin/secret/openai", "internal", "+plugin/secret"));
		ref.setMetadata(null);
		refRepository.save(ref);

		backfillRepository.backfillMetadata("@city", "@city", 10);

		var result = refRepository.findOneByUrlAndOrigin(ref.getUrl(), ref.getOrigin()).orElseThrow();
		assertThat(result.getMetadata().getExpandedTags())
			.containsExactlyInAnyOrder("+plugin/secret/openai", "internal", "+plugin/secret", "+plugin");
	}
}
