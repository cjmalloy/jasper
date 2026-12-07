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
@Profile("sqlite")
public class RefRepositoryImplSqlite implements RefRepositoryCustom {

	@PersistenceContext
	private EntityManager em;

	@Override
	public List<String> findAllPluginTagsInResponses(String url, String origin) {
		return em.createNativeQuery("""
			SELECT DISTINCT j.value AS tag
			FROM ref r, json_each(COALESCE(json_extract(r.metadata, '$.expandedTags'), r.tags)) AS j
			WHERE r.url != :url
				AND EXISTS (SELECT 1 FROM json_each(r.sources) s WHERE s.value = :url)
				AND (j.value LIKE 'plugin/%' OR j.value LIKE '+plugin/%' OR j.value LIKE '\\_plugin/%' ESCAPE '\\' OR j.value = 'plugin' OR j.value = '+plugin' OR j.value = '_plugin')
				AND (:origin = '' OR r.origin = :origin OR r.origin LIKE (:origin || '.%'))
			""", String.class)
			.setParameter("url", url)
			.setParameter("origin", origin)
			.getResultList();
	}

	@Override
	public List<Object[]> countPluginTagsInResponses(String url, String origin) {
		return countPluginTags(url, origin, "json_array(r.url, r.origin)", "(:origin = '' OR r.origin = :origin OR r.origin LIKE (:origin || '.%'))");
	}

	@Override
	public List<Object[]> countLocalPluginTagsInResponses(String url, String origin) {
		return countPluginTags(url, origin, "r.url", "r.origin = :origin");
	}

	private List<Object[]> countPluginTags(String url, String origin, String distinct, String originFilter) {
		return em.createNativeQuery("""
			SELECT j.value AS tag, COUNT(DISTINCT %s)
			FROM ref r, json_each(COALESCE(json_extract(r.metadata, '$.expandedTags'), r.tags)) AS j
			WHERE r.url != :url
				AND EXISTS (SELECT 1 FROM json_each(r.sources) s WHERE s.value = :url)
				AND (j.value LIKE 'plugin/%%' OR j.value LIKE '+plugin/%%' OR j.value LIKE '\\_plugin/%%' ESCAPE '\\' OR j.value = 'plugin' OR j.value = '+plugin' OR j.value = '_plugin')
				AND (r.url GLOB 'tag:/user' OR r.url GLOB 'tag:/user[/?]*' OR r.url GLOB 'tag:/[_+]user' OR r.url GLOB 'tag:/[_+]user[/?]*' OR COALESCE(CASE
					WHEN json_type(r.metadata, '$.obsolete') IN ('true', 'false') THEN json_type(r.metadata, '$.obsolete')
					ELSE CAST(json_extract(r.metadata, '$.obsolete') AS TEXT)
				END, 'false') != 'true')
				AND %s
			GROUP BY j.value
			""".formatted(distinct, originFilter), Object[].class)
			.setParameter("url", url)
			.setParameter("origin", origin)
			.getResultList();
	}

	@Override
	public List<String> findAllUserPluginTagsInResponses(String url, String origin) {
		return em.createNativeQuery("""
			SELECT DISTINCT j.value AS tag
			FROM ref r, json_each(COALESCE(json_extract(r.metadata, '$.expandedTags'), r.tags)) AS j
			WHERE r.url != :url
				AND EXISTS (SELECT 1 FROM json_each(r.sources) s WHERE s.value = :url)
				AND (j.value LIKE 'plugin/user/%' OR j.value LIKE '+plugin/user/%' OR j.value LIKE '\\_plugin/user/%' ESCAPE '\\' OR j.value = 'plugin/user' OR j.value = '+plugin/user' OR j.value = '_plugin/user')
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
				WHEN y.c THEN json_set(y.p, '$.modified', :modified)
				WHEN ref.metadata IS NULL THEN NULL
				ELSE y.p
			END
			FROM (SELECT
				json_patch(json_remove(x.m, '$.responses', '$.internalResponses', '$.plugins', '$.remotePlugins', '$.userUrls'), json_object(
					'responses', json(%s),
					'internalResponses', json(%s),
					'plugins', json(%s),
					'remotePlugins', json(%s),
					'userUrls', json(NULLIF((SELECT json_group_object(k, json(v)) FROM (
						SELECT k, CASE
							WHEN :addUserUrl = ''
								OR NOT EXISTS (SELECT 1 FROM json_each(:addUserTags) a WHERE a.value = k)
								OR EXISTS (SELECT 1 FROM json_each(v) WHERE value = :addUserUrl)
							THEN v
							ELSE json_insert(v, '$[#]', :addUserUrl)
						END AS v FROM (
							SELECT e.key AS k, (SELECT json_group_array(u.value) FROM json_each(e.value) u WHERE u.value != :removeUserUrl) AS v
							FROM json_each(x.m, '$.userUrls') e
							UNION ALL
							SELECT a.value, '[]' FROM json_each(:addUserTags) a
							WHERE NOT EXISTS (SELECT 1 FROM json_each(x.m, '$.userUrls') e WHERE e.key = a.value)
						)
					) WHERE json_array_length(v) > 0), '{}')),
					'newResponse', CASE
						WHEN :newResponse <> '' THEN :newResponse
						WHEN COALESCE(json_extract(x.m, '$.newResponse'), '') = '' THEN NULLIF(:newResponseDefault, '')
						ELSE json_extract(x.m, '$.newResponse')
					END,
					'newReaction', COALESCE(NULLIF(:newReaction, ''), json_extract(x.m, '$.newReaction'))
				)) AS p,
				:touch
					OR (:addResponse <> '' AND (NOT EXISTS (SELECT 1 FROM json_each(x.m, '$.responses') WHERE value = :addResponse)
						OR EXISTS (SELECT 1 FROM json_each(x.m, '$.internalResponses') WHERE value = :addResponse)))
					OR (:addInternalResponse <> '' AND (NOT EXISTS (SELECT 1 FROM json_each(x.m, '$.internalResponses') WHERE value = :addInternalResponse)
						OR EXISTS (SELECT 1 FROM json_each(x.m, '$.responses') WHERE value = :addInternalResponse)))
					OR EXISTS (SELECT 1 FROM json_each(x.m, '$.responses') WHERE value = :removeResponse)
					OR EXISTS (SELECT 1 FROM json_each(x.m, '$.internalResponses') WHERE value = :removeResponse)
					OR EXISTS (SELECT 1 FROM json_each(:removePlugins) d WHERE d.key IN (SELECT key FROM json_each(x.m, '$.plugins')))
					OR EXISTS (SELECT 1 FROM json_each(:removeRemotePlugins) d WHERE d.key IN (SELECT key FROM json_each(x.m, '$.remotePlugins')))
					OR EXISTS (SELECT 1 FROM json_each(x.m, '$.userUrls') e, json_each(e.value) u WHERE u.value = :removeUserUrl) AS c
			FROM (SELECT COALESCE(ref.metadata, '{}') AS m) x) y)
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
				WHEN :%2$s = '' OR EXISTS (SELECT 1 FROM json_each(x.m, '$.%1$s') WHERE value = :%2$s)
				THEN (SELECT json_group_array(value) FROM json_each(x.m, '$.%1$s') WHERE value NOT IN (:removeResponse, :%3$s))
				ELSE json_insert((SELECT json_group_array(value) FROM json_each(x.m, '$.%1$s') WHERE value NOT IN (:removeResponse, :%3$s)), '$[#]', :%2$s)
			END, '[]')""".formatted(field, add, other);
	}

	/**
	 * Decrement counts without going below zero, then increment. Zero counts are removed.
	 */
	private static String counts(String field, String remove, String add) {
		return """
			NULLIF((SELECT json_group_object(k, n) FROM (
				SELECT k, SUM(n) AS n FROM (
					SELECT e.key AS k, MAX(e.value - COALESCE(d.value, 0), 0) AS n
					FROM json_each(x.m, '$.%1$s') e
						LEFT JOIN json_each(:%2$s) d ON d.key = e.key
					UNION ALL
					SELECT key, value FROM json_each(:%3$s)
				) GROUP BY k
			) WHERE n > 0), '{}')""".formatted(field, remove, add);
	}
}
