package jasper.security;

import jasper.component.ConfigCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;

import static org.apache.commons.collections4.CollectionUtils.isNotEmpty;

@Component
public class HostCheck {
	public enum Service { GENERAL, JASPER, SCIM, OPERATOR_IDENTITY }

	private static final Logger logger = LoggerFactory.getLogger(HostCheck.class);

	@Autowired
	ConfigCache configs;

	public boolean validHost(URI uri) {
		return validHost(Service.GENERAL, uri);
	}

	public boolean validHost(Service service, URI uri) {
		if (uri.getHost() == null) return false;
		try {
			resolve(service, uri.getHost());
			return true;
		} catch (IOException e) {
			return false;
		}
	}

	/**
	 * Resolve a host for an outgoing connection. Connecting only to the checked
	 * addresses prevents DNS rebinding between the check and the connection.
	 */
	public InetAddress[] resolve(String host) throws UnknownHostException {
		return resolve(Service.GENERAL, host);
	}

	public InetAddress[] resolve(Service service, String host) throws UnknownHostException {
		var addresses = InetAddress.getAllByName(host);
		checkAddresses(service, host, addresses);
		return addresses;
	}

	public void checkAddresses(Service service, String host, InetAddress... addresses) throws InvalidHostException {
		if (addresses.length == 0 || !validHost(service, host, addresses)) {
			logger.info("Invalid host {}", host);
			throw new InvalidHostException(host);
		}
	}

	private boolean validHost(Service service, String host, InetAddress[] addresses) {
		var root = configs.root();
		var whitelist = switch (service) {
			case SCIM, OPERATOR_IDENTITY -> root.getScimWhitelist();
			case JASPER -> root.getJasperWhitelist();
			case GENERAL -> root.getHostWhitelist();
		};
		if (isNotEmpty(whitelist)) {
			if (!matches(host, whitelist, false)) return false;
		} else if (service != Service.OPERATOR_IDENTITY) {
			for (var address : addresses) {
				if (address.isLoopbackAddress()) return false;
				if (address.isMulticastAddress()) return false;
				if (address.isAnyLocalAddress()) return false;
				if (address.isSiteLocalAddress()) return false;
				if (address.isLinkLocalAddress()) return false;
				var bytes = address.getAddress();
				// Shared IPv4 space (100.64.0.0/10) and unique-local IPv6 (fc00::/7).
				if (bytes.length == 4 && bytes[0] == 100 && (bytes[1] & 0xc0) == 0x40) return false;
				if (bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc) return false;
			}
		}
		if (matches(host, root.getHostBlacklist(), true)) return false;
		for (var address : addresses) {
			if (matches(address.getHostAddress(), root.getHostBlacklist(), true)) return false;
		}
		return true;
	}

	private static boolean matches(String host, List<String> patterns, boolean ignoreScope) {
		if (patterns == null) return false;
		var name = normalize(host, ignoreScope);
		for (var pattern : patterns) {
			var rule = normalize(pattern, ignoreScope);
			if (name.equals(rule)) return true;
			if (rule.startsWith("*.") && name.length() >= rule.length() && name.endsWith(rule.substring(1))) return true;
		}
		return false;
	}

	private static String normalize(String host, boolean ignoreScope) {
		// Canonicalize IP literals so alternate forms (e.g. 93.184.215.014, 1572394766) match the same rule
		try {
			var address = InetAddress.ofLiteral(host);
			// Drop any IPv6 scope ID so it can't be used to dodge a rule for the same address
			if (ignoreScope && address instanceof Inet6Address) address = InetAddress.getByAddress(address.getAddress());
			return address.getHostAddress();
		} catch (UnknownHostException e) {
			throw new IllegalStateException(e);
		} catch (IllegalArgumentException e) {
			if (host.contains(":")) logger.warn("Invalid IPv6 host rule: {}", host);
		}
		return host.toLowerCase(Locale.ROOT).replaceFirst("\\.$", "");
	}

	public static class InvalidHostException extends UnknownHostException {
		public InvalidHostException(String host) {
			super("Invalid host: " + host);
		}
	}
}
