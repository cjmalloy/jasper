package jasper.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jasper.domain.Metadata;
import jasper.domain.MetadataPatch;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Repository
@Profile("!sqlite")
public class RefRepositoryImplPostgres implements RefRepositoryCustom {

	@PersistenceContext
	private EntityManager em;

	@Override
	public List<String> findAllPluginTagsInResponses(String url, String origin) {
		return em.createNativeQuery("""
			SELECT DISTINCT t.tag
			FROM ref r
				CROSS JOIN LATERAL jsonb_array_elements_text(COALESCE(r.metadata->'expandedTags', r.tags)) AS t(tag)
			WHERE r.url != :url
				AND r.sources @> jsonb_build_array(:url)
				AND t.tag ~ '^[_+]?plugin(/|$)'
				AND (:origin = '' OR r.origin = :origin OR r.origin LIKE concat(:origin, '.%'))
			""", String.class)
			.setParameter("url", url)
			.setParameter("origin", origin)
			.getResultList();
	}

	@Override
	public List<Object[]> countPluginTagsInResponses(String url, String origin) {
		return countPluginTags(url, origin, "(r.url, r.origin)", "(:origin = '' OR r.origin = :origin OR r.origin LIKE concat(:origin, '.%'))");
	}

	@Override
	public List<Object[]> countLocalPluginTagsInResponses(String url, String origin) {
		return countPluginTags(url, origin, "r.url", "r.origin = :origin");
	}

	private List<Object[]> countPluginTags(String url, String origin, String distinct, String originFilter) {
		return em.createNativeQuery("""
			SELECT t.tag, COUNT(DISTINCT %s)
			FROM ref r
				CROSS JOIN LATERAL jsonb_array_elements_text(COALESCE(r.metadata->'expandedTags', r.tags)) AS t(tag)
			WHERE r.url != :url
				AND r.sources @> jsonb_build_array(:url)
				AND t.tag ~ '^[_+]?plugin(/|$)'
				AND (r.url ~ '^tag:/[_+]?user([/?]|$)' OR COALESCE(jsonb_object_field_text(r.metadata, 'obsolete'), 'false') != 'true')
				AND %s
			GROUP BY t.tag
			""".formatted(distinct, originFilter), Object[].class)
			.setParameter("url", url)
			.setParameter("origin", origin)
			.getResultList();
	}

	@Override
	public List<String> findAllUserPluginTagsInResponses(String url, String origin) {
		return em.createNativeQuery("""
			SELECT DISTINCT t.tag
			FROM ref r
				CROSS JOIN LATERAL jsonb_array_elements_text(COALESCE(r.metadata->'expandedTags', r.tags)) AS t(tag)
			WHERE r.url != :url
				AND r.sources @> jsonb_build_array(:url)
				AND t.tag ~ '^[_+]?plugin/user(/|$)'
				AND r.origin = :origin
			""", String.class)
			.setParameter("url", url)
			.setParameter("origin", origin)
			.getResultList();
	}

	@Override
	@Transactional
	public Metadata patchMetadata(String url, String origin, MetadataPatch patch) {
		return MetadataPatchQuery.patch(em, PATCH_METADATA, url, origin, patch);
	}

	private static final String PATCH_METADATA = """
		UPDATE ref SET metadata = (
			SELECT CASE
				WHEN y.c THEN y.p || jsonb_build_object('modified', CAST(:modified AS text))
				WHEN ref.metadata IS NULL THEN NULL
				ELSE y.p
			END
			FROM (SELECT
				(x.m - CAST(ARRAY['responses', 'internalResponses', 'plugins', 'remotePlugins', 'userUrls'] AS text[])) || jsonb_strip_nulls(jsonb_build_object(
					'responses', %s,
					'internalResponses', %s,
					'plugins', %s,
					'remotePlugins', %s,
					'userUrls', (SELECT jsonb_object_agg(k, v) FROM (
						SELECT k, CASE
							WHEN CAST(:addUserUrl AS text) = ''
								OR NOT jsonb_exists(CAST(:addUserTags AS jsonb), k)
								OR jsonb_exists(v, CAST(:addUserUrl AS text))
							THEN v
							ELSE v || jsonb_build_array(CAST(:addUserUrl AS text))
						END AS v FROM (
							SELECT e.key AS k, e.value - CAST(:removeUserUrl AS text) AS v
							FROM jsonb_each(x.m->'userUrls') e
							UNION ALL
							SELECT a.tag, CAST('[]' AS jsonb)
							FROM jsonb_array_elements_text(CAST(:addUserTags AS jsonb)) a(tag)
							WHERE NOT jsonb_exists(COALESCE(x.m->'userUrls', CAST('{}' AS jsonb)), a.tag)
						) e
					) u WHERE jsonb_array_length(v) > 0),
					'newResponse', CASE
						WHEN CAST(:newResponse AS text) <> '' THEN CAST(:newResponse AS text)
						WHEN COALESCE(x.m->>'newResponse', '') = '' THEN NULLIF(CAST(:newResponseDefault AS text), '')
						ELSE x.m->>'newResponse'
					END,
					'newReaction', COALESCE(NULLIF(CAST(:newReaction AS text), ''), x.m->>'newReaction')
				)) AS p,
				CAST(:touch AS boolean)
					OR (CAST(:addResponse AS text) <> '' AND (NOT jsonb_exists(COALESCE(x.m->'responses', CAST('[]' AS jsonb)), CAST(:addResponse AS text))
						OR jsonb_exists(COALESCE(x.m->'internalResponses', CAST('[]' AS jsonb)), CAST(:addResponse AS text))))
					OR (CAST(:addInternalResponse AS text) <> '' AND (NOT jsonb_exists(COALESCE(x.m->'internalResponses', CAST('[]' AS jsonb)), CAST(:addInternalResponse AS text))
						OR jsonb_exists(COALESCE(x.m->'responses', CAST('[]' AS jsonb)), CAST(:addInternalResponse AS text))))
					OR jsonb_exists(COALESCE(x.m->'responses', CAST('[]' AS jsonb)), CAST(:removeResponse AS text))
					OR jsonb_exists(COALESCE(x.m->'internalResponses', CAST('[]' AS jsonb)), CAST(:removeResponse AS text))
					OR EXISTS (SELECT 1 FROM jsonb_object_keys(CAST(:removePlugins AS jsonb)) d(k) WHERE jsonb_exists(COALESCE(x.m->'plugins', CAST('{}' AS jsonb)), d.k))
					OR EXISTS (SELECT 1 FROM jsonb_object_keys(CAST(:removeRemotePlugins AS jsonb)) d(k) WHERE jsonb_exists(COALESCE(x.m->'remotePlugins', CAST('{}' AS jsonb)), d.k))
					OR EXISTS (SELECT 1 FROM jsonb_each(COALESCE(x.m->'userUrls', CAST('{}' AS jsonb))) e WHERE jsonb_exists(e.value, CAST(:removeUserUrl AS text))) AS c
			FROM (SELECT COALESCE(ref.metadata, CAST('{}' AS jsonb)) AS m) x) y)
		WHERE url = :url
			AND origin = :origin
		""".formatted(
			responses("responses", "addResponse", "addInternalResponse"),
			responses("internalResponses", "addInternalResponse", "addResponse"),
			counts("plugins", "removePlugins", "addPlugins"),
			counts("remotePlugins", "removeRemotePlugins", "addRemotePlugins"));

	/**
	 * Add a response to one list, removing it from the other list, and remove a deleted response.
	 */
	private static String responses(String field, String add, String other) {
		return """
			NULLIF(CASE
				WHEN CAST(:%2$s AS text) = '' OR jsonb_exists(COALESCE(x.m->'%1$s', CAST('[]' AS jsonb)), CAST(:%2$s AS text))
				THEN (x.m->'%1$s') - CAST(:removeResponse AS text) - CAST(:%3$s AS text)
				ELSE (COALESCE(x.m->'%1$s', CAST('[]' AS jsonb)) - CAST(:removeResponse AS text) - CAST(:%3$s AS text)) || jsonb_build_array(CAST(:%2$s AS text))
			END, CAST('[]' AS jsonb))""".formatted(field, add, other);
	}

	/**
	 * Decrement counts without going below zero, then increment. Zero counts are removed.
	 */
	private static String counts(String field, String remove, String add) {
		return """
			(SELECT jsonb_object_agg(k, n) FROM (
				SELECT k, SUM(n) AS n FROM (
					SELECT e.key AS k, GREATEST(CAST(e.value AS bigint) - COALESCE(CAST(d.value AS bigint), 0), 0) AS n
					FROM jsonb_each_text(x.m->'%1$s') e
						LEFT JOIN jsonb_each_text(CAST(:%2$s AS jsonb)) d ON d.key = e.key
					UNION ALL
					SELECT key, CAST(value AS bigint) FROM jsonb_each_text(CAST(:%3$s AS jsonb))
				) c GROUP BY k
			) s WHERE n > 0)""".formatted(field, remove, add);
	}
}
