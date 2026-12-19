package jasper.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.annotation.Timed;
import jasper.client.OembedClient;
import jasper.component.ConfigCache;
import jasper.errors.NotFoundException;
import jasper.plugin.Oembed;
import jasper.security.Auth;
import jasper.security.HostCheck;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.Map;
import java.util.regex.Pattern;

import static org.apache.commons.lang3.StringUtils.isBlank;

@Service
public class OembedService {
	private static final Logger logger = LoggerFactory.getLogger(OembedService.class);

	@Autowired
	OembedClient oembedClient;

	@Autowired
	ConfigCache configs;

	@Autowired
	HostCheck hostCheck;

	@Autowired
	Auth auth;

	@Autowired
	ObjectMapper objectMapper;

	@Cacheable(value = "oembed-cache", key = "{@auth.getOrigin(), #params.get('theme'), #params.get('maxwidth'), #params.get('maxheight'), #params.get('url')}", unless = "#result == null")
	@Transactional(readOnly = true)
	@PreAuthorize("@auth.canRunFn('fn/oembed', null)")
	@Timed(value = "jasper.service", extraTags = {"service", "oembed"}, histogram = true)
	public JsonNode get(Map<String, String> params) {
		if (isBlank(params.get("url"))) return null;
		var config = getProvider(auth.getOrigin(), params.get("url"));
		if (config == null) return null;
		params.put("format", "json");
		try {
			var uri = new URI(config.getUrl().replace("{format}", "json"));
			if (!hostCheck.validHost(uri)) {
				logger.info("{} Invalid oEmbed host {}", auth.getOrigin(), uri.getHost());
				throw new NotFoundException("Invalid host.");
			}
			return objectMapper.readTree(oembedClient.oembed(uri, params));
		} catch (Exception e) {
			throw new NotFoundException(e.getMessage());
		}
	}

	private Oembed.Endpoints getProvider(String origin, String url) {
		var providers = configs.getAllConfigs(origin, "+plugin/oembed", Oembed.class);
		for (var p : providers) {
			if (p == null) continue;
			for (var e : p.getEndpoints()) {
				if (e.getSchemes() == null || e.getSchemes().isEmpty()) {
					if (url.startsWith(p.getProvider_url())) return e;
					continue;
				}
				for (var s : e.getSchemes()) {
					var regex = Pattern.quote(s).replace("*", "\\E.*\\Q");
					if (url.matches(regex)) return e;
				}
			}
		}
		return null;
	}
}
