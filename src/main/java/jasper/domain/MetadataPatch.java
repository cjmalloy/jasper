package jasper.domain;

import lombok.Getter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jasper.domain.proj.Tag.matchesTemplate;

/**
 * Response and plugin count changes applied to the Metadata of a Ref in a single
 * atomic UPDATE, so concurrent responses to the same source never lose a count.
 * Blank strings mean no change.
 */
@Getter
public class MetadataPatch {
	private String addResponse = "";
	private String addInternalResponse = "";
	private String removeResponse = "";
	private final Map<String, Long> addPlugins = new LinkedHashMap<>();
	private final Map<String, Long> removePlugins = new LinkedHashMap<>();
	private final Map<String, Long> addRemotePlugins = new LinkedHashMap<>();
	private final Map<String, Long> removeRemotePlugins = new LinkedHashMap<>();
	private final List<String> addUserTags = new ArrayList<>();
	private String addUserUrl = "";
	private String removeUserUrl = "";
	/**
	 * Overwrites newResponse.
	 */
	private String newResponse = "";
	/**
	 * Backfills newResponse only if it is blank.
	 */
	private String newResponseDefault = "";
	private String newReaction = "";
	/**
	 * Update the modified timestamp even if no response or count changed.
	 */
	private boolean touch = false;
	private final String modified = Instant.now().toString();

	public MetadataPatch addResponse(String url, boolean internal) {
		if (internal) {
			addInternalResponse = url;
		} else {
			addResponse = url;
		}
		return this;
	}

	public MetadataPatch removeResponse(String url) {
		removeResponse = url;
		return this;
	}

	public MetadataPatch addPlugins(List<String> add, String userUrl, boolean local) {
		for (var plugin : add) {
			if (local) addPlugins.merge(plugin, 1L, Long::sum);
			addRemotePlugins.merge(plugin, 1L, Long::sum);
			if (userUrl != null && matchesTemplate("plugin/user", plugin)) {
				addUserUrl = userUrl;
				if (!addUserTags.contains(plugin)) addUserTags.add(plugin);
			}
		}
		touch = true;
		return this;
	}

	public MetadataPatch removePlugins(List<String> remove, String userUrl, boolean local) {
		for (var plugin : remove) {
			if (local) removePlugins.merge(plugin, 1L, Long::sum);
			removeRemotePlugins.merge(plugin, 1L, Long::sum);
			if (userUrl != null && matchesTemplate("plugin/user", plugin)) removeUserUrl = userUrl;
		}
		return this;
	}

	public MetadataPatch newResponse(String timestamp) {
		newResponse = timestamp;
		return this;
	}

	public MetadataPatch newResponseDefault(String timestamp) {
		newResponseDefault = timestamp;
		return this;
	}

	public MetadataPatch newReaction(String timestamp) {
		newReaction = timestamp;
		return this;
	}
}
