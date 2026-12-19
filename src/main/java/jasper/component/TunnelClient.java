package jasper.component;

import jasper.domain.proj.HasTags;
import jasper.errors.InvalidTunnelException;
import jasper.errors.RetryableTunnelException;
import jasper.errors.TunnelCooldownException;
import jasper.repository.UserRepository;
import jasper.security.HostCheck;
import jasper.security.HostCheck.InvalidHostException;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.client.auth.keyboard.UserInteraction;
import org.apache.sshd.client.keyverifier.ServerKeyVerifier;
import org.apache.sshd.client.session.ClientSession;
import org.apache.sshd.common.SshException;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.session.Session;
import org.apache.sshd.common.session.SessionListener;
import org.apache.sshd.common.util.net.SshdSocketAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.URISyntaxException;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static jasper.config.FeignConfiguration.withLocalJasperPort;
import static jasper.domain.proj.HasTags.authors;
import static jasper.domain.proj.HasTags.hasMatchingTag;
import static jasper.domain.proj.Tag.defaultOrigin;
import static jasper.domain.proj.Tag.reverseOrigin;
import static jasper.plugin.Origin.getOrigin;
import static jasper.plugin.Tunnel.getTunnel;
import static jasper.security.HostCheck.Service.JASPER;
import static jasper.util.Logging.getMessage;
import static org.apache.commons.lang3.StringUtils.isNotBlank;
import static org.apache.commons.lang3.exception.ExceptionUtils.getThrowableList;
import static org.apache.sshd.common.NamedResource.ofName;
import static org.apache.sshd.common.SshConstants.SSH2_DISCONNECT_HOST_KEY_NOT_VERIFIABLE;
import static org.apache.sshd.common.SshConstants.SSH2_DISCONNECT_ILLEGAL_USER_NAME;
import static org.apache.sshd.common.SshConstants.SSH2_DISCONNECT_KEY_EXCHANGE_FAILED;
import static org.apache.sshd.common.SshConstants.SSH2_DISCONNECT_NO_MORE_AUTH_METHODS_AVAILABLE;
import static org.apache.sshd.common.SshConstants.SSH2_DISCONNECT_PROTOCOL_VERSION_NOT_SUPPORTED;
import static org.apache.sshd.common.util.security.SecurityUtils.loadKeyPairIdentities;

@Component
public class TunnelClient {
	private static final Logger logger = LoggerFactory.getLogger(TunnelClient.class);

	@Autowired
	TaskScheduler taskScheduler;

	@Autowired
	HostCheck hostCheck;

	@Autowired
	UserRepository userRepository;

	@Autowired
	Tagger tagger;

	record TunnelInfo(int tunnelPort, int connections, SshClient client, InetAddress peer) {}
	record TunnelKey(String origin, String author, String host, String username, int port) {}
	Map<TunnelKey, TunnelInfo> tunnels = new ConcurrentHashMap<>();
	static final Duration RETRY_COOLDOWN = Duration.ofSeconds(10);
	Map<TunnelKey, Instant> cooldowns = new ConcurrentHashMap<>();

	@Scheduled(fixedDelay = 30, initialDelay = 10, timeUnit = TimeUnit.MINUTES)
	public void log() {
		for (var e : tunnels.entrySet()) {
			logger.info("SSH Tunnel Pool: {} with {} connections", e.getKey(), e.getValue().connections);
		}
	}

	@Scheduled(fixedDelay = 1, timeUnit = TimeUnit.MINUTES)
	public void healthCheck() {
		var now = Instant.now();
		cooldowns.values().removeIf(until -> !until.isAfter(now));
		for (var remote : tunnels.keySet()) {
			tunnels.compute(remote, (k, v) -> {
				if (v == null) {
					logger.debug("Health check found null entry for {}", remote);
					return null;
				}

				if (!v.client.isOpen()) {
					logger.warn("Found closed client for {} with {} connections", remote, v.connections);
					v.client.stop();
					return null;
				}

				// Test SSH connection is responding
				try {
					v.client.getVersion();
					logger.debug("Healthy connection for {} with {} connections", remote, v.connections);
					return v;
				} catch (Exception e) {
					logger.warn("Failed connection test for {} with {} connections: {}", remote, v.connections, getMessage(e));
					v.client.stop();
					return null;
				}
			});
		}
	}

	public void proxy(HasTags remote, ProxyRequest request) {
		var action = hasMatchingTag(remote, "+plugin/origin/tunnel") ? "creating SSH tunnel for" : "connecting to";
		try {
			var config = getOrigin(remote);
			URI url;
			try {
				url = new URI(isNotBlank(config.getProxy()) ? config.getProxy() : remote.getUrl());
			} catch (URISyntaxException e) {
				throw new InvalidTunnelException("Error parsing tunnel URI", e);
			}
			if (!hasMatchingTag(remote, "+plugin/origin/tunnel")) {
				if (url.getHost() == null) throw new InvalidTunnelException("Missing host");
				try {
					hostCheck.resolve(JASPER, url.getHost());
				} catch (InvalidHostException e) {
					throw new InvalidTunnelException(e.getMessage(), e);
				} catch (UnknownHostException e) {
					// Let the request fail as a retryable connection error
				}
				// A nested direct replication must not inherit the outer tunnel.
				withLocalJasperPort(-1, () -> request.go(url));
			} else {
				var users = authors(remote);
				if (users.isEmpty()) {
					throw new InvalidTunnelException("Tunnel requested, but no user signature to lookup private key.");
				}
				var user = userRepository.findOneByQualifiedTag(users.get(0) + remote.getOrigin());
				if (user.isEmpty() || user.get().getKey() == null) {
					throw new InvalidTunnelException("Tunnel requested, but user " + users.get(0) + " does not have a private key set.");
				}
				var tunnel = getTunnel(remote);
				var host = isNotBlank(tunnel.getSshHost()) ? tunnel.getSshHost() : url.getHost();
				var username = linuxUsername(defaultOrigin(isNotBlank(tunnel.getRemoteUser()) ? tunnel.getRemoteUser() : user.get().getTag(), config.getRemote()));
				var port = tunnel.getSshPort();
				var key = new TunnelKey(remote.getOrigin(), users.get(0), host, username, port);
				var tunnelPort = pooledConnection(key, serverKeyVerifier(remote), user.get().getKey());
				try {
					var local = new URI("http://localhost:" + tunnelPort);
					withLocalJasperPort(tunnelPort, () -> request.go(local));
				} catch (URISyntaxException e) {
					killTunnel(key);
					throw new InvalidTunnelException("Error creating tunnel tracker", e);
				} catch (RuntimeException e) {
					// Let the caller classify its own request errors, the same as without a tunnel
					killTunnel(key);
					throw e;
				}
				releaseTunnel(tunnelPort, key);
			}
		} catch (TunnelCooldownException e) {
			logger.debug("{} Skipping SSH tunnel for {} during cooldown: {}",
				remote.getOrigin(), remote.getTitle(), remote.getUrl());
		} catch (RetryableTunnelException e) {
			logger.info("{} Error {} {}: {}",
				remote.getOrigin(), action, remote.getTitle(), remote.getUrl());
			tagger.attachLogs(remote.getUrl(), remote.getOrigin(),
				"Error %s %s: %s".formatted(
					action, remote.getTitle(), remote.getUrl()), getMessage(e));
		} catch (InvalidTunnelException e) {
			logger.error("{} Fatal error {} {}: {}",
				remote.getOrigin(), action, remote.getTitle(), remote.getUrl());
			tagger.attachError(remote.getUrl(), remote.getOrigin(),
				"Fatal error %s %s: %s".formatted(
					action, remote.getTitle(), remote.getUrl()), getMessage(e));
		}
	}

	public record Reservation(URI url, boolean tunneled, Runnable release) implements AutoCloseable {
		@Override
		public void close() {
			release.run();
		}
	}

	public Reservation reserveProxy(HasTags remote) throws RetryableTunnelException {
		var action = hasMatchingTag(remote, "+plugin/origin/tunnel") ? "creating SSH tunnel for" : "connecting to";
		try {
			var config = getOrigin(remote);
			URI url;
			try {
				url = new URI(isNotBlank(config.getProxy()) ? config.getProxy() : remote.getUrl());
			} catch (URISyntaxException e) {
				throw new InvalidTunnelException("Error parsing tunnel URI", e);
			}
			if (!hasMatchingTag(remote, "+plugin/origin/tunnel")) {
				if (url.getHost() == null) throw new InvalidTunnelException("Missing websocket host");
				try {
					hostCheck.resolve(JASPER, url.getHost());
				} catch (InvalidHostException e) {
					throw new InvalidTunnelException(e.getMessage(), e);
				} catch (UnknownHostException e) {
					throw new RetryableTunnelException("Error resolving websocket host", e);
				}
				return new Reservation(url, false, () -> {});
			}
			var users = authors(remote);
			if (users.isEmpty()) {
				throw new InvalidTunnelException("Tunnel requested, but no user signature to lookup private key.");
			}
			var user = userRepository.findOneByQualifiedTag(users.get(0) + remote.getOrigin());
			if (user.isEmpty() || user.get().getKey() == null) {
				throw new InvalidTunnelException("Tunnel requested, but user " + users.get(0) + " does not have a private key set.");
			}
			var tunnel = getTunnel(remote);
			var host = isNotBlank(tunnel.getSshHost()) ? tunnel.getSshHost() : url.getHost();
			var username = linuxUsername(defaultOrigin(isNotBlank(tunnel.getRemoteUser()) ? tunnel.getRemoteUser() : user.get().getTag(), config.getRemote()));
			var port = tunnel.getSshPort();
			var key = new TunnelKey(remote.getOrigin(), users.get(0), host, username, port);
			var tunnelPort = pooledConnection(key, serverKeyVerifier(remote), user.get().getKey());
			try {
				var released = new AtomicBoolean();
				return new Reservation(new URI("http://localhost:" + tunnelPort), true, () -> {
					if (released.compareAndSet(false, true)) releaseTunnel(tunnelPort, key);
				});
			} catch (URISyntaxException e) {
				killTunnel(key);
				throw new InvalidTunnelException("Error creating tunnel tracker", e);
			}
		} catch (TunnelCooldownException e) {
			logger.debug("{} Skipping SSH tunnel for {} during cooldown: {}",
				remote.getOrigin(), remote.getTitle(), remote.getUrl());
			throw e;
		} catch (RetryableTunnelException e) {
			logger.info("{} Error {} {}: {}",
				remote.getOrigin(), action, remote.getTitle(), remote.getUrl());
			tagger.attachLogs(remote.getUrl(), remote.getOrigin(),
				"Error %s %s: %s".formatted(
					action, remote.getTitle(), remote.getUrl()), getMessage(e));
			throw e;
		} catch (InvalidTunnelException e) {
			logger.error("{} Fatal error {} {}: {}",
				remote.getOrigin(), action, remote.getTitle(), remote.getUrl());
			tagger.attachError(remote.getUrl(), remote.getOrigin(),
				"Fatal error %s %s: %s".formatted(
					action, remote.getTitle(), remote.getUrl()), getMessage(e));
			throw e;
		}
	}

	private ServerKeyVerifier serverKeyVerifier(HasTags remote) {
		return (sshdClientSession, remoteAddress, serverKey) -> {
			var fingerprint = KeyUtils.getFingerPrint(serverKey);
			var tunnel = getTunnel(remote);
			if (tunnel.getHostFingerprint() == null) {
				tunnel.setHostFingerprint(fingerprint);
				tagger.plugin(remote.getUrl(), remote.getOrigin(), "+plugin/origin/tunnel", tunnel);
				return true;
			}
			return fingerprint.equals(tunnel.getHostFingerprint());
		};
	}

	public void killProxy(HasTags remote) {
		var config = getOrigin(remote);
		URI url;
		try {
			url = new URI(isNotBlank(config.getProxy()) ? config.getProxy() : remote.getUrl());
		} catch (URISyntaxException e) {
			throw new InvalidTunnelException("Error parsing tunnel URI", e);
		}
		if (hasMatchingTag(remote, "+plugin/origin/tunnel")) {
			var users = authors(remote);
			var tunnel = getTunnel(remote);
			var host = isNotBlank(tunnel.getSshHost()) ? tunnel.getSshHost() : url.getHost();
			var username = linuxUsername(defaultOrigin(isNotBlank(tunnel.getRemoteUser()) ? tunnel.getRemoteUser() : users.get(0), config.getRemote()));
			var port = tunnel.getSshPort();
			killTunnel(new TunnelKey(remote.getOrigin(), users.get(0), host, username, port));
		}
	}

	private int pooledConnection(TunnelKey remote, ServerKeyVerifier serverKeyVerifier, byte[] key) throws RetryableTunnelException {
		var origin = remote.origin();
		var host = remote.host();
		var username = remote.username();
		var port = remote.port();
		try {
			return tunnels.compute(remote, (k, v) -> {
				if (v != null && v.client.isOpen()) {
					// Re-check the connected peer against current policy without DNS, so a lookup failure can't break a live tunnel
					try {
						hostCheck.checkAddresses(JASPER, host, v.peer);
					} catch (InvalidHostException e) {
						throw new InvalidTunnelException(e.getMessage(), e);
					}
					return new TunnelInfo(v.tunnelPort, v.connections + 1, v.client, v.peer);
				}
				var cooldown = cooldowns.get(remote);
				if (cooldown != null && cooldown.isAfter(Instant.now())) {
					throw new RuntimeException(new TunnelCooldownException("SSH tunnel to " + remote + " is cooling down until " + cooldown));
				}
				InetAddress address;
				try {
					address = hostCheck.resolve(JASPER, host)[0];
				} catch (InvalidHostException e) {
					throw new InvalidTunnelException(e.getMessage(), e);
				} catch (UnknownHostException e) {
					cooldowns.put(remote, Instant.now().plus(RETRY_COOLDOWN));
					throw new RuntimeException(new RetryableTunnelException("Error resolving tunnel host", e));
				}
				Iterable<KeyPair> identities;
				try {
					identities = loadKeyPairIdentities(null, ofName(username), new ByteArrayInputStream(key), null);
				} catch (IOException | GeneralSecurityException e) {
					throw new InvalidTunnelException("Error loading tunnel private key", e);
				}
				if (identities == null || !identities.iterator().hasNext()) {
					throw new InvalidTunnelException("Tunnel private key could not be parsed");
				}
				var client = SshClient.setUpDefaultClient();
				try {
					final int[] httpPort = {38022};
					client.setUserInteraction(new GetBanner() {
						@Override
						public void banner(String banner) {
							logger.debug("Received SSH banner: {}", banner);
							try {
								httpPort[0] = Integer.parseInt(banner);
							} catch (Exception e) {
								logger.warn("{} Could not parse tunnel port from banner. Using default {}", origin, httpPort[0]);
							}
						}
					});
					client.setServerKeyVerifier(serverKeyVerifier);
					client.start();
					var session = client.connect(username, address.getHostAddress(), port).verify(30, TimeUnit.SECONDS).getSession();
					identities.forEach(session::addPublicKeyIdentity);
					session.auth().verify(30, TimeUnit.SECONDS);
					var tracker = session.createLocalPortForwardingTracker(0, new SshdSocketAddress("localhost", httpPort[0]));
					var tunnelPort = tracker.getBoundAddress().getPort();
					client.addSessionListener(new SessionListener() {
						@Override
						public void sessionClosed(Session session) {
							logger.debug("{} SSH session closed for {}", origin, remote);
							killTunnel(remote);
						}
					});
					cooldowns.remove(remote);
					return new TunnelInfo(tunnelPort, 1, client, address);
				} catch (Exception e) {
					client.stop();
					logger.debug("{} Error creating tunnel SSH client", origin, e);
					if (isFatal(e)) throw new InvalidTunnelException("Error creating tunnel SSH client", e);
					cooldowns.put(remote, Instant.now().plus(RETRY_COOLDOWN));
					throw new RuntimeException(new RetryableTunnelException("Error creating tunnel SSH client", e));
				}
			}).tunnelPort;
		} catch (RuntimeException e) {
			if (e.getCause() instanceof RetryableTunnelException r) throw r;
			throw e;
		}
	}

	/**
	 * SSH disconnect reasons that will fail the same way on every attempt until
	 * the tunnel configuration, key or remote server is changed.
	 */
	private static final Set<Integer> FATAL_DISCONNECT_CODES = Set.of(
		SSH2_DISCONNECT_KEY_EXCHANGE_FAILED,
		SSH2_DISCONNECT_HOST_KEY_NOT_VERIFIABLE,
		SSH2_DISCONNECT_PROTOCOL_VERSION_NOT_SUPPORTED,
		SSH2_DISCONNECT_NO_MORE_AUTH_METHODS_AVAILABLE,
		SSH2_DISCONNECT_ILLEGAL_USER_NAME);

	/**
	 * Network and transport failures (connection refused, timeouts, unknown
	 * host, reset, broken pipe, session closed, ...) all surface from sshd as
	 * {@link IOException}s and are retryable. Only rejected host keys,
	 * failed authentication, failed algorithm negotiation and unexpected
	 * non-IO errors are fatal.
	 */
	static boolean isFatal(Throwable e) {
		if (getThrowableList(e).stream().anyMatch(cause -> cause instanceof SshException s && FATAL_DISCONNECT_CODES.contains(s.getDisconnectCode()))) return true;
		return !(e instanceof IOException);
	}

	private void releaseTunnel(int tunnelPort, TunnelKey remote) {
		tunnels.compute(remote, (k, v) -> {
			if (v == null) return null;
			if (v.tunnelPort != tunnelPort) return v;
			return new TunnelInfo(v.tunnelPort, v.connections - 1, v.client, v.peer);
		});
		taskScheduler.schedule(() -> cleanupTunnel(tunnelPort, remote), Instant.now().plus(1, ChronoUnit.MINUTES));
	}

	private void cleanupTunnel(int tunnelPort, TunnelKey remote) {
		tunnels.compute(remote, (k, v) -> {
			if (v == null) return null;
			if (v.tunnelPort != tunnelPort) return v;
			if (v.connections <= 0) {
				v.client.stop();
				return null;
			}
			return v;
		});
	}

	private void killTunnel(TunnelKey remote) {
		tunnels.compute(remote, (k, v) -> {
			if (v == null) return null;
			v.client.stop();
			return null;
		});
	}

	public interface ProxyRequest {
		void go(URI url);
	}

	private String linuxUsername(String qualifiedTag) {
		return reverseOrigin(qualifiedTag)
			.replace("_", "")
			.replace("+", "")
			.replace(".", "-")
			.replace("/", "_");
	}

	private static abstract class GetBanner implements UserInteraction {

		public abstract void banner(String banner);

		@Override
		public void welcome(ClientSession session, String banner, String lang) {
			banner(banner.trim());
		}

		@Override
		public String[] interactive(ClientSession session, String name, String instruction, String lang, String[] prompt, boolean[] echo) {
			return new String[0];
		}

		@Override
		public String getUpdatedPassword(ClientSession session, String prompt, String lang) {
			return null;
		}
	}
}
