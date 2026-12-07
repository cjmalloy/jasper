package jasper.domain;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT;
import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY;
import static java.time.ZoneOffset.UTC;

@Getter
@Setter
@Builder(toBuilder = true)
@AllArgsConstructor
@NoArgsConstructor
@JsonInclude(NON_EMPTY)
public class Metadata implements Serializable {

	/**
	 * Fixed-width timestamp format so lexical order matches chronological order when sorting.
	 */
	private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSSSSSSS'Z'").withZone(UTC);

	@Builder.Default
	private String modified = Instant.now().toString();
	/**
	 * Last time a new response was created, ignoring user urls.
	 */
	private String newResponse;
	/**
	 * Last time any response was created or updated, including user urls.
	 */
	private String newReaction;
	private List<String> expandedTags;
	private List<String> responses;
	private List<String> internalResponses;
	private Map<String, Long> plugins;
	private Map<String, Long> remotePlugins;
	private Map<String, List<String>> userUrls;
	@JsonInclude(NON_DEFAULT)
	private boolean obsolete = false;
	@JsonInclude(NON_DEFAULT)
	private boolean regen = false;
	@JsonInclude(NON_DEFAULT)
	private boolean cascade = false;
	/**
	 * Silent write to a replicated origin, or a pulled Ref whose batch is still
	 * being ingested. Not counted in the replication cursor and not replicated.
	 * Cleared once a pulled batch up to a newer Ref is fully ingested.
	 */
	@JsonInclude(NON_DEFAULT)
	private boolean ignored = false;

	/**
	 * Format an instant as a fixed-width timestamp for newResponse and newReaction.
	 */
	public static String timestamp(Instant instant) {
		return TIMESTAMP.format(instant);
	}
}
