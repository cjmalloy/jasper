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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static jasper.component.Meta.expandTags;
import static jasper.util.Archive.isBlank;
import static jasper.util.Archive.nextModified;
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
	Seal seal;

	@Autowired
	Meta meta;

	@Autowired
	Rng rng;

	@Autowired
	Messages messages;

	@Autowired
	PlatformTransactionManager transactionManager;

	@Value("#{environment.matchesProfiles('archive')}")
	boolean archive;

	// Exposed for testing
	Clock ensureUniqueModifiedClock = Clock.systemUTC();

	@Timed(value = "jasper.ref", histogram = true)
	public void create(String rootOrigin, Ref ref) {
		ref.setCreated(Instant.now());
		seal.strip(ref);
		validate.ref(rootOrigin, ref);
		seal.audit(ref);
		rng.update(rootOrigin, ref, null);
		meta.ref(rootOrigin, ref);
		ensureCreateUniqueModified(ref, true);
		meta.sources(rootOrigin, ref, null, true);
		messages.updateRef(ref, null);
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
		var maybeExisting = refRepository.findCurrent(ref.getUrl(), ref.getOrigin());
		if (maybeExisting.isEmpty()) throw new NotFoundException("Ref");
		seal.strip(ref);
		validate.ref(rootOrigin, ref);
		seal.audit(ref);
		rng.update(rootOrigin, ref, maybeExisting.get());
		meta.update(rootOrigin, ref, maybeExisting.get());
		ensureUpdateUniqueModified(ref);
		meta.sources(rootOrigin, ref, maybeExisting.get(), syncSources);
		messages.updateRef(ref, maybeExisting.get());
	}

	@Timed(value = "jasper.ref", histogram = true)
	public void updateResponse(String rootOrigin, Ref ref) {
		var maybeExisting = refRepository.findCurrent(ref.getUrl(), ref.getOrigin());
		if (maybeExisting.isEmpty()) throw new NotFoundException("Ref");
		seal.strip(ref);
		validate.response(rootOrigin, ref);
		seal.audit(ref);
		rng.update(rootOrigin, ref, maybeExisting.get());
		meta.response(rootOrigin, ref);
		ensureUpdateUniqueModified(ref);
		meta.responseSource(rootOrigin, ref, maybeExisting.get());
		messages.updateRef(ref, maybeExisting.get());
	}

	@Timed(value = "jasper.ref", histogram = true)
	public void silent(String rootOrigin, Ref ref) {
		seal.audit(ref);
		var ignored = ref.getMetadata() != null && ref.getMetadata().isIgnored();
		var maybeExisting = refRepository.findOneByUrlAndOrigin(ref.getUrl(), ref.getOrigin());
		if (maybeExisting.isEmpty()) {
			meta.ref(rootOrigin, ref);
		} else {
			meta.update(rootOrigin, ref, maybeExisting.get());
		}
		ref.getMetadata().setIgnored(ignored);
		ensureSilentUniqueModified(ref);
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
		seal.strip(ref);
		if (validation) validate.ref(rootOrigin, ref, stripInvalidPlugins);
		seal.audit(ref);
		Ref maybeExisting = null;
		boolean superseded;
		if (generateMetadata) {
			maybeExisting = refRepository.findOneByUrlAndOrigin(ref.getUrl(), ref.getOrigin()).orElse(null);
			superseded = archive && maybeExisting != null && maybeExisting.getModified().isAfter(ref.getModified());
			// In archive mode received versions are stored unchanged
			if (!archive) rng.update(rootOrigin, ref, maybeExisting);
			if (maybeExisting != null) {
				meta.update(rootOrigin, ref, maybeExisting);
			} else {
				meta.ref(rootOrigin, ref);
			}
		} else {
			ref.setMetadata(Metadata
				.builder()
				.modified(null)
				.regen(true)
				.expandedTags(expandTags(ref.getTags()))
				.build());
			// In archive mode only the newest version in an origin may be current, even before backfill
			superseded = archive && refRepository.existsByUrlAndOriginAndModifiedGreaterThan(ref.getUrl(), ref.getOrigin(), ref.getModified());
			if (archive) ref.getMetadata().setObsolete(superseded);
		}
		ref.getMetadata().setIgnored(ignored);
		pushUniqueModified(ref);
		if (generateMetadata) {
			meta.sources(rootOrigin, ref, maybeExisting);
		} else if (archive) {
			refRepository.setOlderVersionsObsolete(ref.getUrl(), ref.getOrigin(), ref.getModified());
		}
		// Historical versions are not current, only advance the cursor
		if (superseded) {
			if (!ignored) messages.updateCursor(ref.getOrigin(), ref.getModified());
		} else {
			messages.updateRef(ref, maybeExisting);
		}
	}

	@Timed(value = "jasper.ref", histogram = true)
	public void delete(String rootOrigin, String url, String origin) {
		var maybeExisting = refRepository.findOneByUrlAndOrigin(url, origin);
		if (maybeExisting.isEmpty()) return;
		if (archive) {
			archiveDelete(rootOrigin, maybeExisting.get());
			return;
		}
		new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
			refRepository.deleteByUrlAndOrigin(url, origin);
			meta.sources(rootOrigin, null, maybeExisting.get());
			afterCommit(() -> messages.deleteRef(maybeExisting.get()));
		});
	}

	/**
	 * Deleting appends a blank version (tombstone). Deleting a tombstone prunes every version.
	 */
	private void archiveDelete(String rootOrigin, Ref existing) {
		if (isBlank(existing)) {
			var startedAt = Instant.now(ensureUniqueModifiedClock);
			new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
				refRepository.deleteByUrlAndOriginAndModifiedLessThanEqual(existing.getUrl(), existing.getOrigin(), startedAt);
				meta.sources(rootOrigin, null, existing);
			});
			return;
		}
		var tombstone = new Ref();
		tombstone.setUrl(existing.getUrl());
		tombstone.setOrigin(existing.getOrigin());
		meta.ref(rootOrigin, tombstone);
		ensureCreateUniqueModified(tombstone);
		meta.sources(rootOrigin, tombstone, existing);
		afterCommit(() -> {
			messages.deleteRef(existing);
			messages.updateCursor(tombstone.getOrigin(), tombstone.getModified());
		});
	}

	void ensureCreateUniqueModified(Ref ref) {
		ensureCreateUniqueModified(ref, false);
	}

	/**
	 * @param create in archive mode, fail if a current version exists
	 */
	void ensureCreateUniqueModified(Ref ref, boolean create) {
		var count = 0;
		while (true) {
			try {
				count++;
				new TransactionTemplate(transactionManager).execute(status -> {
					if (archive) {
						// The primary key includes modified, so check the current version before appending
						if (create && refRepository.findCurrent(ref.getUrl(), ref.getOrigin()).isPresent()) throw new AlreadyExistsException();
						ref.setModified(nextModified(Instant.now(ensureUniqueModifiedClock), refRepository.getCursor(ref.getOrigin())));
					} else {
						ref.setModified(Instant.now(ensureUniqueModifiedClock));
					}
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
				var offset = count;
				new TransactionTemplate(transactionManager).execute(status -> {
					if (archive) {
						// Append a new version right after the newest one instead of overwriting it,
						// so the origin cursor moves as little as possible
						if (em.contains(ref)) em.detach(ref);
						var newest = refRepository.findOneByUrlAndOrigin(ref.getUrl(), ref.getOrigin());
						if (newest.isPresent()) {
							ref.setCreated(newest.get().getCreated());
							ref.setModified(newest.get().getModified().truncatedTo(ChronoUnit.MICROS).plus(offset, ChronoUnit.MICROS));
						}
						em.persist(ref);
						em.flush();
						return null;
					}
					refRepository.saveAndFlush(ref);
					return null;
				});
				break;
			} catch (DataIntegrityViolationException | PersistenceException | JpaSystemException e) {
				if (!isUniqueModifiedOriginViolation(e, "ref")) throw e;
				if (count > props.getIngestMaxRetry()) {
					if (archive) throw new DuplicateModifiedDateException();
					count = 0;
					cursor = cursor.minusNanos((long) (1000 * Math.random()));
					ref.setModified(cursor);
				} else {
					ref.setModified(ref.getModified().minusMillis(1));
				}
			}
		}
	}

	void ensureUpdateUniqueModified(Ref ref) {
		var cursor = ref.getModified();
		var count = 0;
		while (true) {
			try {
				count++;
				new TransactionTemplate(transactionManager).execute(status -> {
					if (archive) {
						// Append a new version instead of overwriting the current one
						var current = refRepository.findOneByUrlAndOrigin(ref.getUrl(), ref.getOrigin())
							.filter(r -> r.getModified().equals(cursor))
							.orElseThrow(() -> new ModifiedException("Ref"));
						ref.setModified(nextModified(Instant.now(ensureUniqueModifiedClock), refRepository.getCursor(ref.getOrigin())));
						ref.setCreated(current.getCreated());
						em.persist(ref);
						em.flush();
						return null;
					}
					ref.setModified(Instant.now(ensureUniqueModifiedClock));
					var updated = refRepository.optimisticUpdate(
						cursor,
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
					if (updated == 0) {
						throw new ModifiedException("Ref");
					}
					return null;
				});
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

	void pushUniqueModified(Ref ref) {
		try {
			// In archive mode only a repeated push of the same version is updated, otherwise a new version is inserted
			int updated = refRepository.pushAsyncMetadata(ref);
			if (updated == 0) {
				refRepository.save(ref);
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
