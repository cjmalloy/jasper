package jasper.component;

import io.micrometer.core.annotation.Timed;
import jakarta.persistence.EntityManager;
import jasper.domain.Metadata;
import jasper.domain.Ref;
import jasper.repository.RefRepository;
import jasper.repository.RefRepositoryCustom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Predicate;

import static jasper.domain.Metadata.cursor;
import static jasper.domain.Metadata.next;
import static jasper.domain.Metadata.timestamp;
import static jasper.domain.proj.Tag.matchesTemplate;
import static jasper.domain.proj.Tag.qualifiedUserUrl;
import static jasper.domain.proj.Tag.userUrl;
import static jasper.domain.proj.Tag.userUrlOrigin;
import static jasper.repository.spec.OriginSpec.isOrigin;
import static jasper.repository.spec.OriginSpec.isUnderOrigin;
import static jasper.repository.spec.RefSpec.isNotObsolete;
import static jasper.repository.spec.RefSpec.isUrl;
import static jasper.repository.spec.RefSpec.isUrls;
import static java.time.Instant.now;
import static java.util.Comparator.comparingInt;
import static java.util.stream.Collectors.toMap;
import static org.springframework.data.jpa.domain.Specification.not;

@Component
public class Meta {
	private static final Logger logger = LoggerFactory.getLogger(Meta.class);

	/**
	 * Number of sources already updated synchronously on cascade-queued Refs.
	 */
	public static final int SYNC_SOURCES = 2;
	private static final Duration NEW_TOLERANCE = Duration.ofSeconds(5);
	/**
	 * Metadata conflicts retried before marking the Ref for backfill.
	 */
	private static final int METADATA_RETRY = 10;

	@Autowired
	RefRepository refRepository;

	@Autowired
	RefRepositoryCustom refRepositoryCustom;

	@Autowired
	Messages messages;

	@Autowired
	EntityManager em;

	@Autowired
	ConfigCache configs;

	private record UserUrlResponse(String tag, List<String> responses) { }

	@Timed(value = "jasper.meta", histogram = true)
	public void ref(String rootOrigin, Ref ref) {
		if (ref == null) return;
		ref.setMetadata(Metadata
			.builder()
			.expandedTags(expandTags(ref.getTags()))
			.responses(refRepository.findAllResponsesWithoutTag(ref.getUrl(), rootOrigin, "internal"))
			.internalResponses(refRepository.findAllResponsesWithTag(ref.getUrl(), rootOrigin, "internal"))
			.userUrls(refRepositoryCustom.findAllUserPluginTagsInResponses(ref.getUrl(), rootOrigin)
				.stream()
				.map(tag -> new UserUrlResponse(
					tag,
					refRepository.findAllResponseIdsWithTag(ref.getUrl(), rootOrigin, tag)
						.stream()
						.filter(id -> id.getOrigin().equals(rootOrigin))
						.map(id -> qualifiedUserUrl(id.getUrl(), id.getOrigin()))
						.toList()))
				.filter(p -> !p.responses.isEmpty())
				.collect(toMap(UserUrlResponse::tag, UserUrlResponse::responses)))
			.plugins(refRepositoryCustom.countLocalPluginTagsInResponses(ref.getUrl(), ref.getOrigin())
				.stream()
				.collect(toMap(r -> (String) r[0], r -> ((Number) r[1]).longValue())))
			.remotePlugins(refRepositoryCustom.countPluginTagsInResponses(ref.getUrl(), rootOrigin)
				.stream()
				.collect(toMap(r -> (String) r[0], r -> ((Number) r[1]).longValue())))
			.newResponse(orCreated(null, ref))
			.newReaction(orCreated(null, ref))
			.build()
		);
	}

	@Timed(value = "jasper.meta", histogram = true)
	public void update(String rootOrigin, Ref ref, Ref existing) {
		if (existing == null || existing.getMetadata() == null) {
			ref(rootOrigin, ref);
			return;
		}
		if (ref == null) return;
		ref.setMetadata(existing.getMetadata().toBuilder()
			.modified(next(existing.getMetadata().getModified()))
			.expandedTags(expandTags(ref.getTags()))
			.newResponse(newResponse(rootOrigin, existing, existing.getMetadata().getNewResponse()))
			.newReaction(newReaction(rootOrigin, existing, existing.getMetadata().getNewReaction()))
			.obsolete(false)
			.ignored(false)
			.build()
		);
	}

	@Timed(value = "jasper.meta", histogram = true)
	public void response(String rootOrigin, Ref ref) {
		if (ref == null) return;
		ref.setMetadata(Metadata
			.builder()
			.expandedTags(expandTags(ref.getTags()))
			.newResponse(orCreated(null, ref))
			.newReaction(orCreated(null, ref))
			.build()
		);
	}

	@Timed(value = "jasper.meta", histogram = true)
	public void responseSource(String rootOrigin, Ref ref, Ref existing) {
		// A hidden version may now be the newest in its rank, so it must be ranked again
		if (ref != null && existing != null && existing.getTags() != null && existing.getTags().equals(ref.getTags())
			&& (existing.getMetadata() == null || !existing.getMetadata().isObsolete())) {
			reaction(rootOrigin, ref);
			return;
		}
		sources(rootOrigin, ref, existing);
	}

	/**
	 * Update the newReaction timestamp of the sources of a Ref without rebuilding counts.
	 * Sources past {@link #SYNC_SOURCES} are updated by the cascade.
	 */
	private void reaction(String rootOrigin, Ref ref) {
		var timestamp = timestamp(now());
		var sources = (ref.getSources() == null ? List.<String>of() : ref.getSources())
			.stream()
			.limit(SYNC_SOURCES)
			.filter(s -> !s.equals(ref.getUrl()))
			.distinct()
			.toList();
		if (!sources.isEmpty()) for (var source : refRepository.findAll(isUrls(sources).and(isNotObsolete()).and(isUnderOrigin(rootOrigin)))) {
			updateMetadata(rootOrigin, source, s -> {
				if (s.getMetadata() == null) return false;
				s.getMetadata().setNewResponse(newResponse(rootOrigin, s, s.getMetadata().getNewResponse()));
				s.getMetadata().setNewReaction(timestamp);
				return true;
			});
		}
		if (ref.getSources() != null && ref.getSources().size() > SYNC_SOURCES) {
			ref.getMetadata().setCascade(true);
			refRepository.markCascade(ref.getUrl(), ref.getOrigin());
		}
	}

	public static List<String> expandTags(List<String> tags) {
		if (tags == null) return new ArrayList<>();
		var result = new ArrayList<>(tags);
		for (var i = result.size() - 1; i >= 0; i--) {
			var t = result.get(i);
			while (t.contains("/")) {
				t = t.substring(0, t.lastIndexOf("/"));
				if (!result.contains(t)) {
					result.add(t);
				}
			}
		}
		return result;
	}

	@Timed(value = "jasper.meta", histogram = true)
	public void regen(String rootOrigin, Ref ref) {
		var original = ref.getMetadata();
		ref(rootOrigin, ref);
		ref.getMetadata().setModified(next(original == null ? null : original.getModified()));
		ref.getMetadata().setNewResponse(newResponse(rootOrigin, ref, original == null ? null : original.getNewResponse()));
		ref.getMetadata().setNewReaction(newReaction(rootOrigin, ref, original == null ? null : original.getNewReaction()));
		keepOtherOriginUserUrls(rootOrigin, original, ref.getMetadata());
		ref.getMetadata().setIgnored(original != null && original.isIgnored());
		ref.getMetadata().setObsolete(obsolete(rootOrigin, ref));
		if (ref.getMetadata().isObsolete()) return;
		refRepository.updateObsolete(ref.getUrl(), rootOrigin, pinned(rootOrigin));
		var sources = (ref.getSources() == null ? List.<String>of() : ref.getSources())
			.stream()
			.limit(SYNC_SOURCES)
			.filter(s -> !s.equals(ref.getUrl()))
			.distinct()
			.toList();
		if (!sources.isEmpty()) for (var source : refRepository.findAll(isUrls(sources).and(isNotObsolete()).and(isUnderOrigin(rootOrigin)))) {
			cascadeSource(rootOrigin, ref, source);
		}
		ref.getMetadata().setCascade(true);
	}

	public void cascadeSource(String rootOrigin, Ref ref, Ref source) {
		updateMetadata(rootOrigin, source, s -> {
			recomputeSource(rootOrigin, ref, s);
			return true;
		});
	}

	private void recomputeSource(String rootOrigin, Ref ref, Ref source) {
		var original = source.getMetadata();
		ref(rootOrigin, source);
		source.getMetadata().setNewResponse(newResponse(rootOrigin, source, original == null ? null : original.getNewResponse()));
		source.getMetadata().setNewReaction(newReaction(rootOrigin, source, original == null ? null : original.getNewReaction()));
		if (original != null) {
			source.getMetadata().setRegen(original.isRegen());
			source.getMetadata().setCascade(original.isCascade());
			source.getMetadata().setIgnored(original.isIgnored());
		}
		keepOtherOriginUserUrls(rootOrigin, original, source.getMetadata());
		if (ref.getSources() != null && ref.getSources().contains(source.getUrl())) {
			source.getMetadata().setNewReaction(latest(source.getMetadata().getNewReaction(), ref.getModified()));
			if (!userUrl(ref.getUrl()) && isNew(ref)) source.getMetadata().setNewResponse(latest(source.getMetadata().getNewResponse(), ref.getCreated()));
		}
	}

	/**
	 * Optimistic metadata write. On a conflict the update is applied again to a fresh copy,
	 * after {@link #METADATA_RETRY} conflicts the Ref is marked for backfill instead.
	 * @param update mutates the metadata of the Ref, returns false to skip writing
	 * @return true if the metadata was written
	 */
	public boolean updateMetadata(String rootOrigin, Ref ref, Predicate<Ref> update) {
		for (var i = 0; ; i++) {
			detach(ref);
			var cursor = cursor(ref.getMetadata());
			if (!update.test(ref)) return false;
			ref.getMetadata().setModified(next(cursor));
			try {
				if (refRepository.updateMetadata(ref.getUrl(), ref.getOrigin(), cursor, ref.getMetadata()) > 0) {
					messages.updateMetadata(ref);
					return true;
				}
			} catch (DataAccessException e) {
				logger.error("{} Error updating metadata for ({}) {}", rootOrigin, ref.getOrigin(), ref.getUrl(), e);
				return false;
			}
			if (i >= METADATA_RETRY) {
				logger.warn("{} Metadata conflict, marking for backfill ({}) {}", rootOrigin, ref.getOrigin(), ref.getUrl());
				refRepository.markRegen(ref.getUrl(), ref.getOrigin(), Metadata.builder().modified(next(null)).regen(true).build());
				return false;
			}
			var fresh = refRepository.findOneByUrlAndOrigin(ref.getUrl(), ref.getOrigin());
			if (fresh.isEmpty()) return false;
			ref = fresh.get();
		}
	}

	/**
	 * A Ref is new if it has not been modified since it was created.
	 */
	private static boolean isNew(Ref ref) {
		if (ref.getCreated() == null || ref.getModified() == null) return false;
		return Duration.between(ref.getCreated(), ref.getModified()).abs().compareTo(NEW_TOLERANCE) <= 0;
	}

	/**
	 * Use the Ref created date when a metadata timestamp is blank.
	 */
	private static String orCreated(String value, Ref ref) {
		if (value != null && !value.isBlank()) return value;
		return timestamp(ref.getCreated() == null ? now() : ref.getCreated());
	}

	/**
	 * Backfill a blank newResponse from the latest response, or the Ref created date.
	 */
	private String newResponse(String rootOrigin, Ref ref, String value) {
		if (value != null && !value.isBlank()) return value;
		return latest(orCreated(null, ref), refRepository.latestResponseCreated(ref.getUrl(), rootOrigin));
	}

	/**
	 * Backfill a blank newReaction from the latest response, or the Ref created date.
	 */
	private String newReaction(String rootOrigin, Ref ref, String value) {
		if (value != null && !value.isBlank()) return value;
		return latest(orCreated(null, ref), refRepository.latestResponseModified(ref.getUrl(), rootOrigin));
	}

	/**
	 * The later of a metadata timestamp and an instant.
	 */
	private static String latest(String current, Instant time) {
		if (time == null) return current;
		try {
			if (current != null && !Instant.parse(current).isBefore(time)) return current;
		} catch (DateTimeParseException ignored) { }
		return timestamp(time);
	}

	@Timed(value = "jasper.meta", histogram = true)
	public void sources(String rootOrigin, Ref ref, Ref existing) {
		sources(rootOrigin, ref, existing, false);
	}

	/**
	 * Update the Metadata of the sources of a Ref.
	 * @param sync update up to the max-sources limit synchronously instead of
	 *             deferring sources past {@link #SYNC_SOURCES} to the cascade
	 */
	@Timed(value = "jasper.meta", histogram = true)
	public void sources(String rootOrigin, Ref ref, Ref existing, boolean sync) {
		var limit = sync ? configs.root().getMaxSources() : SYNC_SOURCES;
		if (ref == null) {
			// Deleting
			var maybeLatest = refRepository.findAll(isUrl(existing.getUrl()).and(isUnderOrigin(rootOrigin)))
				.stream()
				.max(comparingInt((Ref r) -> rank(rootOrigin, r)).thenComparing(Ref::getModified));
			if (maybeLatest.isPresent()) {
				// Deleting make a shadowed Ref visible
				updateMetadata(rootOrigin, maybeLatest.get(), latest -> {
					if (latest.getMetadata() != null && existing.getMetadata() != null) {
						latest.getMetadata().setNewResponse(existing.getMetadata().getNewResponse());
						latest.getMetadata().setNewReaction(existing.getMetadata().getNewReaction());
					}
					regen(rootOrigin, latest);
					return true;
				});
			} else {
				try (var stream = refRepository.findRemovedSources(existing.getUrl(), rootOrigin)) {
					stream.forEach(source -> removeSource(rootOrigin, existing.getUrl(), source, existing));
				}
			}
			return;
		}

		// Creating or updating (not deleting)
		var cascade = false;
		var wasVisible = existing != null && (existing.getMetadata() == null || !existing.getMetadata().isObsolete());
		var shadowed = refRepository.exists(isUrl(ref.getUrl()).and(isNotObsolete()).and(isUnderOrigin(rootOrigin)).and(not(isOrigin(ref.getOrigin()))));
		refRepository.updateObsolete(ref.getUrl(), rootOrigin, pinned(rootOrigin));
		var obsolete = obsolete(rootOrigin, ref);
		if (ref.getMetadata() != null) ref.getMetadata().setObsolete(obsolete);
		// Obsolete user URLs are still counted in their sources
		if (!userUrl(ref.getUrl())) {
			if (obsolete) {
				// A higher ranked version is visible, only update sources if it was this version
				if (wasVisible) {
					for (var winner : refRepository.findAll(isUrl(ref.getUrl()).and(isNotObsolete()).and(isUnderOrigin(rootOrigin)))) {
						detach(winner);
						if (winner.getMetadata() != null) winner.getMetadata().setObsolete(false);
						rebuildSources(rootOrigin, winner, SYNC_SOURCES);
						messages.updateMetadata(winner);
					}
				}
				return;
			}
			if (shadowed) {
				// This version replaced a different visible version
				rebuildSources(rootOrigin, ref, limit);
				return;
			}
		}
		if (ref.getSources() != null && ref.getSources().size() > limit) {
			cascade = true;
		}

		// Update sources
		var timestamp = timestamp(now());
		var newResponse = existing == null && !userUrl(ref.getUrl());
		var sources = (ref.getSources() == null ? List.<String>of() : ref.getSources())
			.stream()
			.limit(limit)
			.filter(s -> !s.equals(ref.getUrl()))
			.distinct()
			.toList();
		if (!sources.isEmpty()) for (var source : refRepository.findAll(isUrls(sources).and(isNotObsolete()).and(isUnderOrigin(rootOrigin)))) updateMetadata(rootOrigin, source, s -> {
			var metadata = s.getMetadata();
			if (metadata == null) {
				logger.debug("Ref missing metadata: {}", ref.getUrl());
				metadata = Metadata
					.builder()
					.responses(new ArrayList<>())
					.internalResponses(new ArrayList<>())
					.plugins(new HashMap<>())
					.remotePlugins(new HashMap<>())
					.build();
			}
			metadata.setNewResponse(newResponse(rootOrigin, s, metadata.getNewResponse()));
			if (ref.hasTag("internal")) {
				metadata.addInternalResponse(ref.getUrl());
			} else {
				metadata.addResponse(ref.getUrl());
			}
			if (existing != null) {
				metadata.removePlugins(existing.getExpandedTags().stream()
						.filter(tag -> matchesTemplate("plugin", tag))
						.toList(),
					rootUserUrl(rootOrigin, existing.getUrl(), existing.getOrigin()),
					existing.getOrigin().equals(s.getOrigin()));
			}
			metadata.addPlugins(ref.getExpandedTags().stream()
				.filter(tag -> matchesTemplate("plugin", tag))
				.toList(),
				rootUserUrl(rootOrigin, ref.getUrl(), ref.getOrigin()),
				ref.getOrigin().equals(s.getOrigin()));
			metadata.setNewReaction(timestamp);
			if (newResponse) metadata.setNewResponse(timestamp);
			s.setMetadata(metadata);
			return true;
		});

		if (existing != null && existing.getSources() != null) {
			// Updating
			var syncRemoved = existing.getSources()
					.stream()
					.limit(limit)
					.filter(s -> !s.equals(existing.getUrl()) && (ref.getSources() == null || !ref.getSources().contains(s)))
					.toList();
			var removed = refRepository.findAll(isUrls(syncRemoved).and(isNotObsolete()).and(isUnderOrigin(rootOrigin)));
			for (var source : removed) {
				removeSource(rootOrigin, existing.getUrl(), source, existing);
			}
			if (!cascade) {
				var removedSources = existing.getSources()
					.stream()
					.filter(s -> !s.equals(existing.getUrl()) && (ref.getSources() == null || !ref.getSources().contains(s)))
					.count();
				if (removedSources > syncRemoved.size()) {
					cascade = true;
				}
			}
		}
		if (cascade) {
			ref.getMetadata().setCascade(true);
			refRepository.markCascade(ref.getUrl(), ref.getOrigin());
		}
	}

	private void removeSource(String rootOrigin, String url, Ref source, Ref existing) {
		updateMetadata(rootOrigin, source, s -> {
			if (s.getMetadata() == null) return false;
			s.getMetadata().remove(url);
			if (existing != null) {
				s.getMetadata().removePlugins(existing.getExpandedTags().stream()
						.filter(tag -> matchesTemplate("plugin", tag))
						.toList(),
					rootUserUrl(rootOrigin, url, existing.getOrigin()),
					existing.getOrigin().equals(s.getOrigin()));
			}
			return true;
		});
	}

	// Regen only rebuilds the user URLs of the root origin, tenants in other origins keep theirs
	private static void keepOtherOriginUserUrls(String rootOrigin, Metadata original, Metadata metadata) {
		if (original == null || original.getUserUrls() == null) return;
		original.getUserUrls().forEach((tag, urls) -> {
			var list = new ArrayList<>(metadata.getUserUrls().getOrDefault(tag, List.of()));
			urls.stream()
				.filter(url -> url != null && !userUrlOrigin(url).equals(rootOrigin) && !list.contains(url))
				.forEach(list::add);
			if (!list.isEmpty()) metadata.getUserUrls().put(tag, list);
		});
	}

	private static String rootUserUrl(String rootOrigin, String url, String origin) {
		if (!origin.equals(rootOrigin)) return null;
		return qualifiedUserUrl(url, origin);
	}

	/**
	 * Rebuild the source metadata when the visible version of a Ref changes.
	 * Sources only cited by the previously visible version are rebuilt as well.
	 * Sources past the limit are updated by the cascade.
	 */
	private void rebuildSources(String rootOrigin, Ref ref, int limit) {
		var sources = new ArrayList<String>();
		if (ref.getSources() != null) ref.getSources().stream()
			.limit(limit)
			.filter(s -> !s.equals(ref.getUrl()))
			.distinct()
			.forEach(sources::add);
		refRepository.findRemovedSourceUrls(ref.getUrl(), rootOrigin).stream()
			.filter(s -> !sources.contains(s))
			.forEach(sources::add);
		if (!sources.isEmpty()) for (var source : refRepository.findAll(isUrls(sources).and(isNotObsolete()).and(isUnderOrigin(rootOrigin)))) {
			cascadeSource(rootOrigin, ref, source);
		}
		if (ref.getSources() != null && ref.getSources().size() > limit) {
			if (ref.getMetadata() != null) ref.getMetadata().setCascade(true);
			refRepository.markCascade(ref.getUrl(), ref.getOrigin());
		}
	}

	/**
	 * Check if a higher ranked version of a Ref exists.
	 */
	private boolean obsolete(String rootOrigin, Ref ref) {
		return refRepository.higherRankExists(ref.getUrl(), rootOrigin, pinned(rootOrigin), rank(rootOrigin, ref), ref.getModified());
	}

	/**
	 * Refs are only ranked by plugin/pinned if the plugin is installed in the root origin.
	 */
	private boolean pinned(String rootOrigin) {
		return configs.getPlugin("plugin/pinned", rootOrigin).isPresent();
	}

	/**
	 * Only the highest ranked version of a Ref is not obsolete, the newest version wins within a rank.
	 * @return 2 if pinned in the root origin, 1 if pinned in another origin, otherwise 0
	 */
	private int rank(String rootOrigin, Ref ref) {
		if (!ref.hasTag("plugin/pinned") || !pinned(rootOrigin)) return 0;
		return ref.getOrigin().equals(rootOrigin) ? 2 : 1;
	}

	/**
	 * Only metadata is written, so make sure a stale copy of the content is never flushed.
	 */
	private void detach(Ref ref) {
		if (em.contains(ref)) em.detach(ref);
	}
}
