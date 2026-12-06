package jasper.component;

import jasper.domain.Ref;
import jasper.repository.spec.QualifiedTag;
import jasper.security.Auth;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.ScopeNotActiveException;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;

import static jasper.domain.proj.Tag.TAG_LEN;
import static jasper.domain.proj.Tag.prefix;
import static jasper.domain.proj.Tag.publicTag;
import static jasper.security.AuthoritiesConstants.ADMIN;
import static jasper.security.AuthoritiesConstants.EDITOR;
import static jasper.security.AuthoritiesConstants.MOD;
import static org.apache.commons.codec.digest.DigestUtils.sha256Hex;

@Component
public class Seal {
	/**
	 * Lowercase basic ISO-8601 so the timestamp is a valid tag, e.g. 20261202t121800z.
	 */
	private static final DateTimeFormatter SYSTEM_SEAL_FORMAT = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

	@Autowired
	Auth auth;

	@Autowired
	ConfigCache configs;

	/**
	 * Remove seals the current user is not allowed to keep.
	 * Mod and editor seals are removed by non-mods and non-editors respectively.
	 * Cursor seals are removed on every user edit except by admins.
	 * System edits keep all seals.
	 */
	public void strip(Ref ref) {
		var root = configs.root();
		try {
			if (auth.getAuthentication() == null) return;
			if (!auth.hasRole(MOD)) ref.removeTags(root.getModSeals());
			if (!auth.hasRole(EDITOR)) ref.removeTags(root.getEditorSeals());
			if (!auth.hasRole(ADMIN)) ref.removeTags(root.getCursorSeals());
		} catch (ScopeNotActiveException e) {
			// System edits keep all seals
		}
	}

	/**
	 * Add an audit seal for the current user, or a timestamped system seal
	 * for system edits such as replication (which preserves modified and created).
	 */
	public void audit(Ref ref) {
		QualifiedTag editor = null;
		try {
			if (auth.getAuthentication() != null) {
				editor = auth.getUserTag();
				// Anonymous user edits are not attributable
				if (editor == null) return;
			}
		} catch (ScopeNotActiveException ignored) { }
		if (ref.getTags() != null) ref.setTags(new ArrayList<>(ref.getTags()));
		if (editor != null) {
			ref.addTag(userSeal(editor.tag));
		} else {
			ref.removeTag("_seal/system");
			ref.addTag("_seal/system/" + SYSTEM_SEAL_FORMAT.format(Instant.now()).toLowerCase());
		}
	}

	/**
	 * Audit seal for a user tag. User tags may be up to TAG_LEN long, so long
	 * seals are truncated and suffixed with a hash of the full user tag to avoid collisions.
	 */
	static String userSeal(String userTag) {
		var seal = prefix("_seal", publicTag(userTag));
		if (seal.length() <= TAG_LEN) return seal;
		var hash = sha256Hex(userTag).substring(0, 8);
		var truncated = seal.substring(0, TAG_LEN - hash.length() - 1).replaceAll("[./]+$", "");
		return truncated + "." + hash;
	}
}
