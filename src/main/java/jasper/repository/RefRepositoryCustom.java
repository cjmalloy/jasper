package jasper.repository;

import jakarta.persistence.EntityManager;
import jasper.domain.Ref;
import org.springframework.data.jpa.domain.Specification;

import java.util.List;

/**
 * Database-specific plugin tag queries (native SQL with LATERAL/json_each) and capped candidate counts.
 * Implementations are selected via @Profile.
 */
public interface RefRepositoryCustom {
	List<String> findAllPluginTagsInResponses(String url, String origin);
	List<Object[]> countPluginTagsInResponses(String url, String origin);
	List<Object[]> countLocalPluginTagsInResponses(String url, String origin);
	List<String> findAllUserPluginTagsInResponses(String url, String origin);
	int countAtMost(Specification<Ref> spec, int limit);

	static int countAtMost(EntityManager em, Specification<Ref> spec, int limit) {
		var cb = em.getCriteriaBuilder();
		var cq = cb.createQuery(Integer.class);
		var root = cq.from(Ref.class);
		cq.select(cb.literal(1));
		var predicate = spec.toPredicate(root, cq, cb);
		if (predicate != null) {
			cq.where(predicate);
		}
		return em.createQuery(cq).setMaxResults(limit).getResultList().size();
	}
}
