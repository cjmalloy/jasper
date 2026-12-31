package jasper.component;

import io.micrometer.core.annotation.Timed;
import jasper.domain.Ref;
import jasper.repository.RefRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.Optional;

import static jasper.domain.proj.HasTags.hasMatchingTag;
import static jasper.plugin.Cache.bannedOrBroken;
import static jasper.plugin.Cache.getCache;
import static jasper.util.Logging.getMessage;

@Component
public class Proxy {
	private static final Logger logger = LoggerFactory.getLogger(Proxy.class);

	@Autowired
	RefRepository refRepository;

	@Autowired
	Fetch fetch;

	@Autowired
	Optional<FileCache> fileCache;

	@Autowired
	Tagger tagger;

	@Autowired
	Images images;

	@Timed(value = "jasper.proxy")
	public Ref stat(String url, String origin) {
		return refRepository.findOneByUrlAndOrigin(url, origin).orElse(null);
	}

	@Timed(value = "jasper.proxy")
	public String fetchString(String url) {
		return fetchString(url, null, false);
	}

	@Timed(value = "jasper.proxy")
	public String fetchString(String url, String origin, boolean cache) {
		if (cache && fileCache.isPresent()) {
			return fileCache.get().fetchString(url, origin);
		}
		if (hasMatchingTag(stat(url, origin), "+plugin/error")) return null;
		try (var res = fetch.doScrape(url, origin)) {
			if (res == null) return null;
			return new String(res.getInputStream().readAllBytes());
		} catch (Exception e) {
			if (refRepository.existsByUrlAndOrigin(url, origin)) {
				tagger.attachError(origin,
					errorParent(url, origin),
					"Error Fetching String", getMessage(e));
			}
		}
		return null;
	}

	@Timed(value = "jasper.proxy")
	public InputStream fetch(String url, String origin) {
		if (fileCache.isPresent()) {
			return fileCache.get().fetch(url, origin);
		}
		var ref = stat(url, origin);
		if (hasMatchingTag(ref, "+plugin/error") || bannedOrBroken(getCache(ref))) return null;
		try {
			var res = fetch.doScrape(url, origin);
			if (res == null) return null;
			return res.getInputStream();
		} catch (Exception e) {
			tagger.attachError(origin,
				errorParent(url, origin),
				"Error Proxying", getMessage(e));
			return null;
		}
	}

	@Timed(value = "jasper.proxy")
	public InputStream fetchThumbnail(String url, String origin) {
		if (fileCache.isPresent()) {
			return fileCache.get().fetchThumbnail(url, origin);
		}
		var ref = stat(url, origin);
		var fullSize = getCache(ref);
		if (hasMatchingTag(ref, "+plugin/error") || bannedOrBroken(fullSize)) return null;
		if (fullSize != null && fullSize.isThumbnail()) {
			return fetch(url, origin);
		}
		try (var res = fetch.doScrape(url, origin)) {
			if (res == null) return null;
			return switch (images.thumbnail(res.getInputStream())) {
				case Images.Thumbnail t -> new ByteArrayInputStream(t.data());
				case Images.AlreadySmall s -> {
					// The full size image is already small enough to be a thumbnail
					// Set this as a thumbnail to disable future attempts
					fullSize.setThumbnail(true);
					tagger.plugin(url, origin, "_plugin/cache", fullSize, "-_plugin/delta/cache");
					yield fetch(url, origin);
				}
				case Images.Unsupported u -> null;
				case Images.Failed f -> {
					tagger.attachError(origin,
						refRepository.findOneByUrlAndOrigin(url, origin).orElseThrow(),
						"Error creating thumbnail");
					yield null;
				}
			};
		} catch (Exception e) {
			tagger.attachError(origin,
				refRepository.findOneByUrlAndOrigin(url, origin).orElseThrow(),
				"Error creating thumbnail", getMessage(e));
			return null;
		}
	}

	/**
	 * Never overwrite existing cache data, a failed proxy does not mean the file is gone.
	 */
	private Ref errorParent(String url, String origin) {
		return refRepository.findOneByUrlAndOrigin(url, origin)
			.orElseGet(() -> tagger.plugin(url, origin, "_plugin/cache", null));
	}

	@Timed(value = "jasper.proxy")
	public Ref statThumbnail(String url, String origin) {
		var ref = stat(url, origin);
		var config = getCache(ref);
		if (config == null || config.isThumbnail()) return ref;
		var thumbnailId = "t_" + config.getId();
		var thumbnailUrl = "cache:" + thumbnailId;
		return stat(thumbnailUrl, origin);
	}

}
