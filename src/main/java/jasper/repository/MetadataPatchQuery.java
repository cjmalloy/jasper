package jasper.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jasper.domain.Metadata;
import jasper.domain.MetadataPatch;

class MetadataPatchQuery {
	private static final ObjectMapper mapper = new ObjectMapper();

	static Metadata patch(EntityManager em, String sql, String url, String origin, MetadataPatch patch) {
		var updated = em.createNativeQuery(sql)
			.setParameter("url", url)
			.setParameter("origin", origin)
			.setParameter("addResponse", patch.getAddResponse())
			.setParameter("addInternalResponse", patch.getAddInternalResponse())
			.setParameter("removeResponse", patch.getRemoveResponse())
			.setParameter("addPlugins", json(patch.getAddPlugins()))
			.setParameter("removePlugins", json(patch.getRemovePlugins()))
			.setParameter("addRemotePlugins", json(patch.getAddRemotePlugins()))
			.setParameter("removeRemotePlugins", json(patch.getRemoveRemotePlugins()))
			.setParameter("addUserTags", json(patch.getAddUserTags()))
			.setParameter("addUserUrl", patch.getAddUserUrl())
			.setParameter("removeUserUrl", patch.getRemoveUserUrl())
			.setParameter("newResponse", patch.getNewResponse())
			.setParameter("newResponseDefault", patch.getNewResponseDefault())
			.setParameter("newReaction", patch.getNewReaction())
			.setParameter("touch", patch.isTouch())
			.setParameter("modified", patch.getModified())
			.executeUpdate();
		if (updated == 0) return null;
		return em.createQuery("SELECT r.metadata FROM Ref r WHERE r.url = :url AND r.origin = :origin", Metadata.class)
			.setParameter("url", url)
			.setParameter("origin", origin)
			.getSingleResult();
	}

	private static String json(Object value) {
		try {
			return mapper.writeValueAsString(value);
		} catch (JsonProcessingException e) {
			throw new IllegalArgumentException(e);
		}
	}
}
