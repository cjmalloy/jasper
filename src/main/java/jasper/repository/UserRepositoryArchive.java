package jasper.repository;

import jasper.domain.User;
import org.springframework.context.annotation.Profile;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

import static jasper.repository.spec.TagSpec.isLatest;
import static jasper.util.Archive.isBlank;

/**
 * Archive mode User repository. Replaces {@link UserRepository}, which is only a bean without the archive profile.
 */
@Repository
@Profile("archive")
@Transactional(readOnly = true)
public interface UserRepositoryArchive extends UserRepository {

	/**
	 * A blank current version is a tombstone and is treated as missing.
	 */
	@Override
	default Optional<User> findCurrent(String qualifiedTag) {
		return findOneByQualifiedTag(qualifiedTag).filter(u -> !isBlank(u));
	}

	@Override
	default boolean existsCurrent(String qualifiedTag) {
		return findCurrent(qualifiedTag).isPresent();
	}

	@Override
	default List<User> findAllCurrent(Specification<User> spec) {
		return findAll(spec.and(isLatest())).stream()
			.filter(u -> !isBlank(u))
			.toList();
	}
}
