package jasper.component;

import jasper.plugin.Oembed;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

@Component
public class OembedProviders {

	@Autowired
	ConfigCache configs;

	public Oembed.Endpoints getProvider(String origin, String url) {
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
