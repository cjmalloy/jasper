package jasper.repository;

import jasper.domain.Metadata;
import jasper.domain.MetadataPatch;

import java.util.List;

/**
 * Database-specific plugin tag queries (native SQL with LATERAL/json_each).
 * Implementations are selected via @Profile.
 */
public interface RefRepositoryCustom {
	List<String> findAllPluginTagsInResponses(String url, String origin);
	List<Object[]> countPluginTagsInResponses(String url, String origin);
	List<Object[]> countLocalPluginTagsInResponses(String url, String origin);
	List<String> findAllUserPluginTagsInResponses(String url, String origin);

	/**
	 * Apply response and plugin count changes in a single UPDATE so concurrent
	 * patches to the same Ref never lose an update. Empty response lists and count maps are removed.
	 * Metadata is only created for a Ref without any if the patch changes it.
	 * @return the patched metadata, or null if the Ref does not exist or has no metadata
	 */
	Metadata patchMetadata(String url, String origin, MetadataPatch patch);
}
