package jasper.component;

import io.micrometer.core.annotation.Timed;
import jakarta.persistence.EntityExistsException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import jakarta.persistence.RollbackException;
import jasper.config.Props;
import jasper.domain.User;
import jasper.errors.AlreadyExistsException;
import jasper.errors.DuplicateModifiedDateException;
import jasper.errors.InvalidPushException;
import jasper.errors.ModifiedException;
import jasper.errors.NotFoundException;
import jasper.repository.UserRepository;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter;
import org.apache.sshd.common.util.security.SecurityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Instant;

import static jasper.component.Replicator.deletedTag;
import static jasper.component.Replicator.deletorTag;
import static jasper.component.Replicator.isDeletorTag;
import static jasper.util.DbConstraint.isPkViolation;
import static jasper.util.DbConstraint.isUniqueModifiedOriginViolation;
import static jasper.util.Transactions.afterCommit;


@Component
public class IngestUser {
	private static final Logger logger = LoggerFactory.getLogger(IngestUser.class);

	@Autowired
	Props props;

	@Autowired
	UserRepository userRepository;

	@Autowired
	EntityManager em;

	@Autowired
	Messages messages;

	@Autowired
	PlatformTransactionManager transactionManager;

	// Exposed for testing
	Clock ensureUniqueModifiedClock = Clock.systemUTC();

	public static void generateSshKeys(User user, Integer size, String comment) throws GeneralSecurityException, IOException {
		int bits = size == null ? 4096 : size;
		if (bits < 4096) throw new IllegalArgumentException("RSA keySize must be at least 4096 bits");
		var generator = SecurityUtils.getKeyPairGenerator("RSA");
		generator.initialize(bits);
		var keys = generator.generateKeyPair();

		var privateKey = new ByteArrayOutputStream();
		var publicKey = new ByteArrayOutputStream();
		var writer = OpenSSHKeyPairResourceWriter.INSTANCE;
		writer.writePrivateKey(keys, null, null, privateKey);
		writer.writePublicKey(keys.getPublic(), comment == null ? KeyUtils.getFingerPrint(keys.getPublic()) : comment, publicKey);
		user.setKey(privateKey.toByteArray());
		user.setPubKey(publicKey.toString().trim().getBytes());
	}

	@Timed(value = "jasper.user", histogram = true)
	public void create(User user) {
		if (isDeletorTag(user.getTag())) {
			if (userRepository.existsByQualifiedTag(deletedTag(user.getQualifiedTag()))) throw new AlreadyExistsException();
			if (existingTombstone(user)) return;
		} else {
			delete(deletorTag(user.getQualifiedTag()));
		}
		try {
			ensureCreateUniqueModified(user);
		} catch (AlreadyExistsException e) {
			// Tombstone created concurrently
			if (isDeletorTag(user.getTag()) && existingTombstone(user)) return;
			throw e;
		}
		messages.updateUser(user);
	}

	@Timed(value = "jasper.user", histogram = true)
	public void update(User user) {
		if (!userRepository.existsByQualifiedTag(user.getQualifiedTag())) throw new NotFoundException("User");
		ensureUpdateUniqueModified(user);
		messages.updateUser(user);
	}

	@Timed(value = "jasper.user", histogram = true)
	public void push(User user) {
		try {
			userRepository.save(user);
		} catch (DataIntegrityViolationException | PersistenceException | JpaSystemException e) {
			if (e instanceof EntityExistsException) throw new AlreadyExistsException();
			if (isPkViolation(e, "users")) throw new AlreadyExistsException();
			if (isUniqueModifiedOriginViolation(e, "users")) throw new DuplicateModifiedDateException();
			throw e;
		} catch (TransactionSystemException e) {
			if (e.getCause() instanceof RollbackException r) {
				if (r.getCause() instanceof jakarta.validation.ConstraintViolationException) throw new InvalidPushException();
			}
			throw e;
		}
		if (isDeletorTag(user.getTag())) {
			delete(deletedTag(user.getQualifiedTag()));
		}
		messages.updateUser(user);
	}

	@Timed(value = "jasper.user", histogram = true)
	public void delete(String qualifiedTag) {
		userRepository.deleteByQualifiedTag(qualifiedTag);
		afterCommit(() -> messages.deleteUser(qualifiedTag));
	}

	private boolean existingTombstone(User user) {
		var existing = userRepository.findOneByQualifiedTag(user.getQualifiedTag());
		existing.ifPresent(e -> user.setModified(e.getModified()));
		return existing.isPresent();
	}

	void ensureCreateUniqueModified(User user) {
		var count = 0;
		while (true) {
			try {
				count++;
				TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
				transactionTemplate.execute(status -> {
					user.setModified(Instant.now(ensureUniqueModifiedClock));
					em.persist(user);
					em.flush();
					return null;
				});
				break;
			} catch (DataIntegrityViolationException | PersistenceException | JpaSystemException e) {
				if (e instanceof EntityExistsException) throw new AlreadyExistsException();
				if (isPkViolation(e, "users")) throw new AlreadyExistsException();
				if (isUniqueModifiedOriginViolation(e, "users")) {
					if (count > props.getIngestMaxRetry()) throw new DuplicateModifiedDateException();
					continue;
				}
				throw e;
			}
		}
	}

	void ensureUpdateUniqueModified(User user) {
		var cursor = user.getModified();
		var count = 0;
		while (true) {
			try {
				count++;
				TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
				transactionTemplate.execute(status -> {
					user.setModified(Instant.now(ensureUniqueModifiedClock));
					var updated = userRepository.optimisticUpdate(
						cursor,
						user.getTag(),
						user.getOrigin(),
						user.getName(),
						user.getRole(),
						user.getReadAccess(),
						user.getWriteAccess(),
						user.getTagReadAccess(),
						user.getTagWriteAccess(),
						user.getModified(),
						user.getKey(),
						user.getPubKey(),
						user.getAuthorizedKeys(),
						user.getExternal());
					if (updated == 0) {
						throw new ModifiedException("User");
					}
					return null;
				});
				break;
			} catch (DataIntegrityViolationException | PersistenceException | JpaSystemException e) {
				if (isUniqueModifiedOriginViolation(e, "users")) {
					if (count > props.getIngestMaxRetry()) throw new DuplicateModifiedDateException();
					continue;
				}
				throw e;
			}
		}
	}

}
