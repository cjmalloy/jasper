package jasper.util;

import com.fasterxml.jackson.databind.JsonNode;
import jasper.domain.Ext;
import jasper.domain.Plugin;
import jasper.domain.Ref;
import jasper.domain.Template;
import jasper.domain.User;
import jasper.domain.proj.RefView;

import java.time.Instant;
import java.util.Collection;

import static jasper.domain.proj.Tag.matchesTag;
import static java.time.temporal.ChronoUnit.MICROS;

import static org.apache.commons.lang3.StringUtils.isEmpty;

/**
 * In archive mode a blank version is a tombstone: every non-key content field is empty.
 * The key (url or tag, origin) and date fields (modified, published, created) are not considered,
 * since they may still be set on a deleted Ref. Audit seals are added on every write, so _seal tags are ignored.
 */
public final class Archive {

	private Archive() {}

	public static boolean isBlank(Ref ref) {
		if (ref.hasTag("plugin/delete")) return true;
		return isEmpty(ref.getTitle())
			&& isEmpty(ref.getComment())
			&& noContentTags(ref.getTags())
			&& empty(ref.getSources())
			&& empty(ref.getAlternateUrls())
			&& empty(ref.getPlugins());
	}

	public static boolean isBlank(RefView ref) {
		if (ref.getTags() != null && ref.getTags().stream().anyMatch(t -> matchesTag("plugin/delete", t))) return true;
		return isEmpty(ref.getTitle())
			&& isEmpty(ref.getComment())
			&& noContentTags(ref.getTags())
			&& empty(ref.getSources())
			&& empty(ref.getAlternateUrls())
			&& empty(ref.getPlugins());
	}

	public static boolean isBlank(Ext ext) {
		return isEmpty(ext.getName())
			&& empty(ext.getConfig());
	}

	public static boolean isBlank(Plugin plugin) {
		return isEmpty(plugin.getName())
			&& empty(plugin.getConfig())
			&& empty(plugin.getSchema())
			&& empty(plugin.getDefaults());
	}

	public static boolean isBlank(Template template) {
		return isEmpty(template.getName())
			&& empty(template.getConfig())
			&& empty(template.getSchema())
			&& empty(template.getDefaults());
	}

	public static boolean isBlank(User user) {
		return isEmpty(user.getName())
			&& isEmpty(user.getRole())
			&& empty(user.getReadAccess())
			&& empty(user.getWriteAccess())
			&& empty(user.getTagReadAccess())
			&& empty(user.getTagWriteAccess())
			&& (user.getKey() == null || user.getKey().length == 0)
			&& (user.getPubKey() == null || user.getPubKey().length == 0)
			&& isEmpty(user.getAuthorizedKeys())
			&& (user.getExternal() == null || empty(user.getExternal().getIds()));
	}

	/**
	 * Modified date for a local write. Pushed versions may be newer than
	 * the local clock, so a local version must sort after the origin cursor to become current.
	 * Postgres stores microseconds.
	 */
	public static Instant nextModified(Instant now, Instant cursor) {
		if (cursor == null || now.truncatedTo(MICROS).isAfter(cursor)) return now.truncatedTo(MICROS);
		return cursor.truncatedTo(MICROS).plus(1, MICROS);
	}

	private static boolean noContentTags(Collection<String> tags) {
		return tags == null || tags.stream().allMatch(t -> matchesTag("_seal", t));
	}

	private static boolean empty(Collection<?> c) {
		return c == null || c.isEmpty();
	}

	private static boolean empty(JsonNode node) {
		return node == null || node.isNull() || node.isMissingNode() || node.isContainerNode() && node.isEmpty();
	}
}
