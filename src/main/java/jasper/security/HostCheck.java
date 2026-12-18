package jasper.security;

import jasper.component.ConfigCache;
import jasper.component.TunnelClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

import static org.apache.commons.collections4.CollectionUtils.isNotEmpty;

@Component
public class HostCheck {
	private static final Logger logger = LoggerFactory.getLogger(HostCheck.class);

	@Autowired
	ConfigCache configs;

	@Autowired
	ObjectProvider<TunnelClient> tunnelClient;

	/**
	 * Localhost is only allowed for the local end of an open SSH tunnel.
	 */
	public boolean isTunnel(URI uri) {
		if (!"http".equals(uri.getScheme()) || !"localhost".equals(uri.getHost())) return false;
		var tunnels = tunnelClient == null ? null : tunnelClient.getIfAvailable();
		return tunnels != null && tunnels.isTunnelPort(uri.getPort());
	}

	public boolean validHost(URI uri) {
		if (isTunnel(uri)) return true;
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
		if (root.getHostWhitelist() != null && !root.getHostWhitelist().isEmpty()) {
			if (!whitelisted(host)) return false;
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
		if (isNotEmpty(root.getHostBlacklist())) {
			for (var h : root.getHostBlacklist()) {
				if (host.equals(h)) return false;
			}
		}
		return true;
	}

	private boolean whitelisted(String host) {
		for (var h : configs.root().getHostWhitelist()) {
			if (host.equals(h)) return true;
		}
		return false;
	}

	public static class InvalidHostException extends UnknownHostException {
		public InvalidHostException(String host) {
			super("Invalid host: " + host);
		}
	}
}
