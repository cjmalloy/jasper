package jasper.repository;

/**
 * Database-specific metadata backfill (bulk UPDATE with CTEs/JSON aggregation).
 * Implementations are selected via @Profile.
 */
public interface BackfillRepository {
	/**
	 * Regenerate flagged metadata in the origin and sub-origins, computed as seen from the root origin.
	 */
	int backfillMetadata(String rootOrigin, String origin, int batchSize);
}
