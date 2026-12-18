package jasper.security;

import jasper.component.ConfigCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;

import static org.apache.commons.collections4.CollectionUtils.isNotEmpty;

@Component
public class HostCheck {
	private static final Logger logger = LoggerFactory.getLogger(HostCheck.class);

	@Autowired
	ConfigCache configs;

	public boolean validHost(URI uri) {
		if (uri.getHost() == null) return false;
		try {
			return validHost(uri.getHost(), InetAddress.getAllByName(uri.getHost()));
		} catch (IOException e) {
			return false;
		}
	}

	/**
	 * Resolve a host for an outgoing connection. Connecting only to the checked
	 * addresses prevents DNS rebinding between the check and the connection.
	 */
	public InetAddress[] resolve(String host) throws UnknownHostException {
		var addresses = InetAddress.getAllByName(host);
		if (!validHost(host, addresses)) {
			logger.info("Invalid host {}", host);
			throw new InvalidHostException(host);
		}
		return addresses;
	}

	private boolean validHost(String host, InetAddress[] addresses) {
		var root = configs.root();
		if (isNotEmpty(root.getHostWhitelist())) {
			if (!matches(host, root.getHostWhitelist())) return false;
		} else {
			for (var address : addresses) {
				if (address.isLoopbackAddress()) return false;
				if (address.isMulticastAddress()) return false;
				if (address.isAnyLocalAddress()) return false;
				if (address.isSiteLocalAddress()) return false;
				if (address.isLinkLocalAddress()) return false;
				if (address.getAddress().length == 16 && (address.getAddress()[0] & 0xfe) == 0xfc) return false;
			}
		}
		return !matches(host, root.getHostBlacklist());
	}

	private static boolean matches(String host, List<String> patterns) {
		if (patterns == null) return false;
		var name = host.toLowerCase(Locale.ROOT).replaceFirst("\\.$", "");
		for (var pattern : patterns) {
			var rule = pattern.toLowerCase(Locale.ROOT).replaceFirst("\\.$", "");
			if (name.equals(rule)) return true;
			if (rule.startsWith("*.") && name.length() >= rule.length() && name.endsWith(rule.substring(1))) return true;
		}
		return false;
	}

	public static class InvalidHostException extends UnknownHostException {
		public InvalidHostException(String host) {
			super("Invalid host: " + host);
		}
	}
}
