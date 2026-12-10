package jasper.repository;

import jasper.domain.Ref;
import jasper.domain.RefId;
import org.springframework.data.repository.NoRepositoryBean;
import org.springframework.data.repository.Repository;

/**
 * Database-specific metadata backfill (bulk UPDATE with CTEs/JSON aggregation).
 * Declared with @Query in profile-specific sub-interfaces.
 */
@NoRepositoryBean
public interface BackfillRepository extends Repository<Ref, RefId> {
	/**
	 * Regenerate flagged metadata in the origin and sub-origins, computed as seen from the root origin.
	 * @param pinned if plugin/pinned is installed in the root origin, so pinned Refs rank higher
	 */
	int backfillMetadata(String rootOrigin, String origin, boolean pinned, int batchSize);
}
