package jasper.component;

import io.micrometer.core.annotation.Timed;
import jakarta.persistence.EntityExistsException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.RollbackException;
import jasper.config.Props;
import jasper.domain.Metadata;
import jasper.domain.Ref;
import jasper.errors.AlreadyExistsException;
import jasper.errors.DuplicateModifiedDateException;
import jasper.errors.InvalidPushException;
import jasper.errors.ModifiedException;
import jasper.errors.NotFoundException;
import jasper.repository.RefRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.function.Consumer;

import static jasper.component.Meta.expandTags;
import static jasper.domain.Metadata.cursor;
import static jasper.domain.Metadata.next;
import static jasper.util.DbConstraint.isPkViolation;
import static jasper.util.DbConstraint.isUniqueModifiedOriginViolation;
import static jasper.util.Transactions.afterCommit;

@Component
public class Ingest {
	private static final Logger logger = LoggerFactory.getLogger(Ingest.class);

	@Autowired
	Props props;

	@Autowired
	RefRepository refRepository;

	@Autowired
	EntityManager em;

	@Autowired
	Validate validate;

	@Autowired
	Meta meta;

	@Autowired
	Rng rng;

	@Autowired
	Messages messages;

	@Autowired
	PlatformTransactionManager transactionManager;

	// Exposed for testing
	Clock ensureUniqueModifiedClock = Clock.systemUTC();

	@Timed(value = "jasper.ref", histogram = true)
	public void create(String rootOrigin, Ref ref) {
		ref.setCreated(Instant.now());
		validate.ref(rootOrigin, ref);
		rng.update(rootOrigin, ref, null);
		meta.ref(rootOrigin, ref);
		ensureCreateUniqueModified(ref);
		meta.sources(rootOrigin, ref, null, true);
		messages.updateRef(ref);
	}

	@Timed(value = "jasper.ref", histogram = true)
	public void update(String rootOrigin, Ref ref) {
		update(rootOrigin, ref, false);
	}

	/**
	 * @param syncSources update all sources synchronously instead of deferring to the cascade
	 */
	@Timed(value = "jasper.ref", histogram = true)
	public void update(String rootOrigin, Ref ref, boolean syncSources) {
		var maybeExisting = refRepository.findOneByUrlAndOrigin(ref.getUrl(), ref.getOrigin());
		if (maybeExisting.isEmpty()) throw new NotFoundException("Ref");
		validate.ref(rootOrigin, ref);
		rng.update(rootOrigin, ref, maybeExisting.get());
		meta.update(rootOrigin, ref, maybeExisting.get());
		ensureUpdateUniqueModified(ref, maybeExisting.get(), existing -> meta.update(rootOrigin, ref, existing));
		meta.sources(rootOrigin, ref, maybeExisting.get(), syncSources);
		messages.updateRef(ref);
	}

	@Timed(value = "jasper.ref", histogram = true)
	public void updateResponse(String rootOrigin, Ref ref) {
		var maybeExisting = refRepository.findOneByUrlAndOrigin(ref.getUrl(), ref.getOrigin());
		if (maybeExisting.isEmpty()) throw new NotFoundException("Ref");
		validate.response(rootOrigin, ref);
		rng.update(rootOrigin, ref, maybeExisting.get());
		meta.response(rootOrigin, ref);
		ensureUpdateUniqueModified(ref, maybeExisting.get(), existing -> meta.response(rootOrigin, ref));
		meta.responseSource(rootOrigin, ref, maybeExisting.get());
		messages.updateRef(ref);
	}

	@Timed(value = "jasper.ref", histogram = true)
	public void silent(String rootOrigin, Ref ref) {
		var ignored = ref.getMetadata() != null && ref.getMetadata().isIgnored();
		var maybeExisting = refRepository.findOneByUrlAndOrigin(ref.getUrl(), ref.getOrigin());
		if (maybeExisting.isEmpty()) {
			meta.ref(rootOrigin, ref);
			ref.getMetadata().setIgnored(ignored);
			ensureSilentUniqueModified(ref);
		} else {
			silentUpdate(ref, maybeExisting.get(), existing -> {
				meta.update(rootOrigin, ref, existing);
				ref.getMetadata().setIgnored(ignored);
			});
		}
		meta.sources(rootOrigin, ref, maybeExisting.orElse(null));
		messages.updateSilentRef(ref);
	}

	@Timed(value = "jasper.ref", histogram = true)
	public void push(String rootOrigin, Ref ref, boolean validation, boolean stripInvalidPlugins) {
		push(rootOrigin, ref, validation, stripInvalidPlugins, false);
	}

	/**
	 * @param ignored mark the Ref as ignored until the whole pulled batch is ingested
	 */
	@Timed(value = "jasper.ref", histogram = true)
	public void push(String rootOrigin, Ref ref, boolean validation, boolean stripInvalidPlugins, boolean ignored) {
		var generateMetadata = ref.getModified() == null || ref.getModified().isAfter(Instant.now().minus(5, ChronoUnit.MINUTES));
		if (validation) validate.ref(rootOrigin, ref, stripInvalidPlugins);
		Ref maybeExisting = null;
		if (generateMetadata) {
			maybeExisting = refRepository.findOneByUrlAndOrigin(ref.getUrl(), ref.getOrigin()).orElse(null);
			rng.update(rootOrigin, ref, maybeExisting);
			if (maybeExisting != null) {
				meta.update(rootOrigin, ref, maybeExisting);
			} else {
				meta.ref(rootOrigin, ref);
			}
		} else {
			ref.setMetadata(Metadata
				.builder()
				.modified(next(null))
				.regen(true)
				.expandedTags(expandTags(ref.getTags()))
				.build());
		}
		ref.getMetadata().setIgnored(ignored);
		if (generateMetadata && maybeExisting != null) {
			pushUniqueModified(ref, maybeExisting, existing -> {
				meta.update(rootOrigin, ref, existing);
				ref.getMetadata().setIgnored(ignored);
			});
		} else {
			pushUniqueModified(ref, null, null);
		}
		if (generateMetadata) meta.sources(rootOrigin, ref, maybeExisting);
		messages.updateRef(ref);
	}

	@Transactional
	@Timed(value = "jasper.ref", histogram = true)
	public void delete(String rootOrigin, String url, String origin) {
		var maybeExisting = refRepository.findOneByUrlAndOrigin(url, origin);
		if (maybeExisting.isEmpty()) return;
		refRepository.deleteByUrlAndOrigin(url, origin);
		meta.sources(rootOrigin, null, maybeExisting.get());
		afterCommit(() -> messages.deleteRef(maybeExisting.get()));
	}

	void ensureCreateUniqueModified(Ref ref) {
		var count = 0;
		while (true) {
			try {
				count++;
				new TransactionTemplate(transactionManager).execute(status -> {
					ref.setModified(Instant.now(ensureUniqueModifiedClock));
					em.persist(ref);
					em.flush();
					return null;
				});
				break;
			} catch (DataIntegrityViolationException | PersistenceException | JpaSystemException e) {
				if (e instanceof EntityExistsException) throw new AlreadyExistsException();
				if (isPkViolation(e, "ref")) throw new AlreadyExistsException();
				if (isUniqueModifiedOriginViolation(e, "ref")) {
					if (count > props.getIngestMaxRetry()) throw new DuplicateModifiedDateException();
					continue;
				}
				throw e;
			}
		}
	}

	void ensureSilentUniqueModified(Ref ref) {
		var cursor = ref.getModified();
		var count = 0;
		while (true) {
			try {
				count++;
				new TransactionTemplate(transactionManager).execute(status -> {
					refRepository.saveAndFlush(ref);
					return null;
				});
				break;
			} catch (DataIntegrityViolationException | PersistenceException | JpaSystemException e) {
				if (!isUniqueModifiedOriginViolation(e, "ref")) throw e;
				if (count > props.getIngestMaxRetry()) {
					count = 0;
					cursor = cursor.minusNanos((long) (1000 * Math.random()));
					ref.setModified(cursor);
				} else {
					ref.setModified(ref.getModified().minusMillis(1));
				}
			}
		}
	}

	/**
	 * @param metadata regenerate the metadata of the Ref from a fresh copy after a metadata conflict
	 */
	void ensureUpdateUniqueModified(Ref ref, Ref existing, Consumer<Ref> metadata) {
		var cursor = ref.getModified();
		var count = 0;
		var conflicts = 0;
		while (true) {
			try {
				count++;
				var metadataCursor = cursor(existing.getMetadata());
				var updated = new TransactionTemplate(transactionManager).execute(status -> {
					ref.setModified(Instant.now(ensureUniqueModifiedClock));
					return refRepository.optimisticUpdate(
						cursor,
						metadataCursor,
						ref.getUrl(),
						ref.getOrigin(),
						ref.getTitle(),
						ref.getComment(),
						ref.getTags(),
						ref.getSources(),
						ref.getAlternateUrls(),
						ref.getPlugins(),
						ref.getMetadata(),
						ref.getPublished(),
						ref.getModified());
				});
				if (updated == 0) {
					var fresh = metadataConflict(existing, cursor);
					if (fresh == null || conflicts++ >= props.getIngestMaxRetry()) throw new ModifiedException("Ref");
					existing = fresh;
					metadata.accept(existing);
					continue;
				}
				break;
			} catch (DataIntegrityViolationException | PersistenceException | JpaSystemException e) {
				if (isUniqueModifiedOriginViolation(e, "ref")) {
					if (count > props.getIngestMaxRetry()) throw new DuplicateModifiedDateException();
					continue;
				}
				throw e;
			}
		}
	}

	/**
	 * Re-read a Ref after a failed optimistic write.
	 * @param modified only a metadata conflict if the Ref was not modified, or null to skip the check
	 * @return the fresh Ref if only the metadata was modified concurrently, otherwise null
	 */
	private Ref metadataConflict(Ref existing, Instant modified) {
		if (em.contains(existing)) em.detach(existing);
		var fresh = refRepository.findOneByUrlAndOrigin(existing.getUrl(), existing.getOrigin()).orElse(null);
		if (fresh == null) return null;
		if (em.contains(fresh)) em.detach(fresh);
		if (modified != null && !modified.equals(fresh.getModified())) return null;
		return fresh;
	}

	/**
	 * Silent writes keep the modified date of the Ref, but metadata is still optimistic.
	 * @param metadata regenerate the metadata of the Ref from a fresh copy after a metadata conflict
	 */
	void silentUpdate(Ref ref, Ref existing, Consumer<Ref> metadata) {
		if (em.contains(ref)) em.detach(ref);
		metadata.accept(existing);
		var cursor = ref.getModified();
		var count = 0;
		var conflicts = 0;
		while (true) {
			try {
				count++;
				var metadataCursor = cursor(existing.getMetadata());
				var updated = new TransactionTemplate(transactionManager).execute(status -> refRepository.silentUpdate(
					metadataCursor,
					ref.getUrl(),
					ref.getOrigin(),
					ref.getTitle(),
					ref.getComment(),
					ref.getTags(),
					ref.getSources(),
					ref.getAlternateUrls(),
					ref.getPlugins(),
					ref.getMetadata(),
					ref.getPublished(),
					ref.getModified()));
				if (updated == 0) {
					var fresh = metadataConflict(existing, null);
					if (fresh == null) {
						// Deleted concurrently
						ensureSilentUniqueModified(ref);
						return;
					}
					if (conflicts++ >= props.getIngestMaxRetry()) throw new ModifiedException("Ref");
					existing = fresh;
					metadata.accept(existing);
					continue;
				}
				break;
			} catch (DataIntegrityViolationException | PersistenceException | JpaSystemException e) {
				if (!isUniqueModifiedOriginViolation(e, "ref")) throw e;
				if (count > props.getIngestMaxRetry()) {
					count = 0;
					cursor = cursor.minusNanos((long) (1000 * Math.random()));
					ref.setModified(cursor);
				} else {
					ref.setModified(ref.getModified().minusMillis(1));
				}
			}
		}
	}

	/**
	 * @param existing the Ref being replaced if metadata was generated, otherwise null to merge without checking
	 * @param metadata regenerate the metadata of the Ref from a fresh copy after a metadata conflict
	 */
	void pushUniqueModified(Ref ref, Ref existing, Consumer<Ref> metadata) {
		var conflicts = 0;
		try {
			while (true) {
				var updated = refRepository.pushAsyncMetadata(
					existing == null ? null : cursor(existing.getMetadata()),
					ref.getUrl(),
					ref.getOrigin(),
					ref.getTitle(),
					ref.getComment(),
					ref.getTags(),
					ref.getSources(),
					ref.getAlternateUrls(),
					ref.getPlugins(),
					ref.getMetadata(),
					ref.getPublished(),
					ref.getModified());
				if (updated > 0) return;
				if (existing != null) {
					var fresh = metadataConflict(existing, null);
					if (fresh != null) {
						if (conflicts++ >= props.getIngestMaxRetry()) throw new ModifiedException("Ref");
						existing = fresh;
						metadata.accept(existing);
						continue;
					}
				}
				refRepository.save(ref);
				return;
			}
		} catch (DataIntegrityViolationException | PersistenceException | JpaSystemException e) {
			if (e instanceof EntityExistsException) throw new AlreadyExistsException();
			if (isPkViolation(e, "ref")) throw new AlreadyExistsException();
			if (isUniqueModifiedOriginViolation(e, "ref")) throw new DuplicateModifiedDateException();
			throw e;
		} catch (TransactionSystemException e) {
			if (e.getCause() instanceof RollbackException r) {
				if (r.getCause() instanceof jakarta.validation.ConstraintViolationException) throw new InvalidPushException();
			}
			throw e;
		}
	}

}
