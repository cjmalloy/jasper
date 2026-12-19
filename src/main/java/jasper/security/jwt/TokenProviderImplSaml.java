package jasper.security.jwt;

import jasper.component.ConfigCache;
import jasper.config.Config.SecurityConfig;
import jasper.config.Props;
import jasper.management.SecurityMetersService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXParseException;

import javax.xml.XMLConstants;
import javax.xml.crypto.MarshalException;
import javax.xml.crypto.dsig.CanonicalizationMethod;
import javax.xml.crypto.dsig.Reference;
import javax.xml.crypto.dsig.Transform;
import javax.xml.crypto.dsig.XMLSignature;
import javax.xml.crypto.dsig.XMLSignatureException;
import javax.xml.crypto.dsig.XMLSignatureFactory;
import javax.xml.crypto.dsig.dom.DOMValidateContext;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import static jasper.domain.proj.HasOrigin.formatOrigin;
import static jasper.domain.proj.HasOrigin.isSubOrigin;
import static jasper.domain.proj.Tag.tagOrigin;
import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.isNotBlank;

/**
 * Validates a base64 encoded, signed SAML 2.0 Response or Assertion sent as the bearer token.
 * The signature must verify against the IdP certificates in the security samlCertificate.
 * Attributes become claims (multiple values joined with commas) read by the same *Claim settings as JWT.
 * The subject NameID becomes "sub", the Issuer "iss", the Audience "aud" and the AuthnInstant "iat".
 * The security clientId is the required Audience (SP entity ID).
 */
public class TokenProviderImplSaml extends IdpTokenProvider {
	private final Logger logger = LoggerFactory.getLogger(TokenProviderImplSaml.class);

	private static final String INVALID_SAML_TOKEN = "Invalid SAML token.";
	static final String SAML_NS = "urn:oasis:names:tc:SAML:2.0:assertion";
	static final String SAMLP_NS = "urn:oasis:names:tc:SAML:2.0:protocol";
	static final String SUCCESS = "urn:oasis:names:tc:SAML:2.0:status:Success";
	static final String BEARER = "urn:oasis:names:tc:SAML:2.0:cm:bearer";
	private static final Set<String> CANONICALIZATIONS = Set.of(
		CanonicalizationMethod.EXCLUSIVE,
		CanonicalizationMethod.INCLUSIVE,
		"http://www.w3.org/2006/12/xml-c14n11");
	private static final Set<String> RESERVED_CLAIMS = Set.of("sub", "iss", "aud", "iat");

	Map<String, List<PublicKey>> keys = new ConcurrentHashMap<>();
	AtomicLong securityGeneration = new AtomicLong();

	private final SecurityMetersService securityMetersService;

	public TokenProviderImplSaml(Props props, ConfigCache caches, SecurityMetersService securityMetersService) {
		super(props, caches);
		this.securityMetersService = securityMetersService;
		caches.securityUpdate(origin -> {
			securityGeneration.incrementAndGet();
			keys.keySet().removeIf(k -> isSubOrigin(origin, tagOrigin(k)));
		});
	}

	@Override
	boolean supports(SecurityConfig idp) {
		return "saml".equals(idp.getMode());
	}

	@Override
	RuntimeException invalidToken(String message) {
		return new SamlException(Kind.INVALID, message);
	}

	@Override
	Check check(String token, String origin, SecurityConfig idp) {
		if (getKeys(origin, idp.getIdp()).isEmpty()) {
			logger.error("{} No SAML certificate for origin {} in security settings ({})", origin, formatOrigin(origin), idp.getIdp());
			return new Check(null, null);
		}
		try {
			return Check.valid(verify(token, origin, idp));
		} catch (SamlException e) {
			logger.trace("{} " + INVALID_SAML_TOKEN, origin, e);
			return switch (e.kind) {
				case MALFORMED -> Check.invalid(false, securityMetersService::trackTokenMalformed);
				case UNSUPPORTED -> Check.invalid(false, securityMetersService::trackTokenUnsupported);
				case SIGNATURE -> Check.invalid(true, securityMetersService::trackTokenInvalidSignature);
				case EXPIRED -> Check.invalid(true, securityMetersService::trackTokenExpired);
				case AUDIENCE -> Check.invalid(true, securityMetersService::trackTokenInvalidAudience);
				case UNVERIFIED_EMAIL -> Check.invalid(true, securityMetersService::trackUnverifiedEmail);
				case INVALID -> Check.invalid(true, () -> {});
			};
		}
	}

	List<PublicKey> getKeys(String origin, String idp) {
		var generation = securityGeneration.get();
		var key = idp + origin;
		var result = keys.computeIfAbsent(key, k -> {
			var security = idpSettings(origin, idp);
			return security == null ? List.of() : parseCertificates(origin, security.getSamlCertificate());
		});
		// Settings changed while building: removeIf may have missed the pending entry
		if (generation != securityGeneration.get()) keys.remove(key, result);
		return result;
	}

	private List<PublicKey> parseCertificates(String origin, String pem) {
		if (isBlank(pem)) return List.of();
		try {
			var bytes = pem.contains("-----BEGIN")
				? pem.getBytes(StandardCharsets.US_ASCII)
				: Base64.getMimeDecoder().decode(pem);
			return CertificateFactory.getInstance("X.509")
				.generateCertificates(new ByteArrayInputStream(bytes))
				.stream()
				.map(Certificate::getPublicKey)
				.toList();
		} catch (CertificateException | IllegalArgumentException e) {
			logger.error("{} Invalid SAML certificate for origin {} in security settings", origin, formatOrigin(origin), e);
			return List.of();
		}
	}

	Claims verify(String token, String origin, SecurityConfig security) {
		var keys = getKeys(origin, security.getIdp());
		var doc = parse(decode(token));
		uniqueIds(doc);
		var root = doc.getDocumentElement();
		Element assertion;
		if (is(root, SAMLP_NS, "Response")) {
			var status = child(child(root, SAMLP_NS, "Status"), SAMLP_NS, "StatusCode");
			if (status == null || !SUCCESS.equals(status.getAttribute("Value"))) throw new SamlException(Kind.INVALID, "Response status is not success");
			if (!children(root, SAML_NS, "EncryptedAssertion").isEmpty()) throw new SamlException(Kind.UNSUPPORTED, "Encrypted assertions are not supported");
			var assertions = children(root, SAML_NS, "Assertion");
			if (assertions.size() != 1) throw new SamlException(Kind.MALFORMED, "Response must contain exactly one assertion");
			assertion = assertions.getFirst();
			var responseSigned = !children(root, XMLSignature.XMLNS, "Signature").isEmpty();
			if (responseSigned) verifySignature(root, keys);
			if (responseSigned && children(assertion, XMLSignature.XMLNS, "Signature").isEmpty()) {
				logger.trace("{} Assertion signed by the response", origin);
			} else {
				verifySignature(assertion, keys);
			}
		} else if (is(root, SAML_NS, "Assertion")) {
			assertion = root;
			verifySignature(assertion, keys);
		} else {
			throw new SamlException(Kind.MALFORMED, "Not a SAML Response or Assertion");
		}
		version(root);
		version(assertion);
		return claims(assertion, security);
	}

	static final Duration AUTHN_CLOCK_SKEW = Duration.ofSeconds(60);

	private Claims claims(Element assertion, SecurityConfig security) {
		var now = Instant.now();
		var claims = new HashMap<String, Object>();
		var expires = false;
		var subject = child(assertion, SAML_NS, "Subject");
		if (subject == null) throw new SamlException(Kind.MALFORMED, "Missing subject");
		if (child(subject, SAML_NS, "EncryptedID") != null) throw new SamlException(Kind.UNSUPPORTED, "Encrypted NameID is not supported");
		var nameId = child(subject, SAML_NS, "NameID");
		if (nameId != null) claims.put("sub", nameId.getTextContent().trim());
		var confirmations = children(subject, SAML_NS, "SubjectConfirmation");
		if (!confirmations.isEmpty()) {
			bearerConfirmation(confirmations, now);
			expires = true;
		}
		var conditions = child(assertion, SAML_NS, "Conditions");
		expires |= checkTimes(conditions, now);
		checkConditions(conditions);
		if (!expires) throw new SamlException(Kind.MALFORMED, "Assertion has no NotOnOrAfter");
		var restrictions = conditions == null ? List.<Element>of() : children(conditions, SAML_NS, "AudienceRestriction");
		if (isBlank(security.getClientId())) {
			if (!restrictions.isEmpty()) throw new SamlException(Kind.AUDIENCE, "Invalid Audience");
		} else {
			if (restrictions.isEmpty()) throw new SamlException(Kind.AUDIENCE, "Invalid Audience");
			var audience = new LinkedHashSet<String>();
			for (var restriction : restrictions) {
				var values = children(restriction, SAML_NS, "Audience").stream().map(a -> a.getTextContent().trim()).toList();
				if (!values.contains(security.getClientId())) throw new SamlException(Kind.AUDIENCE, "Invalid Audience");
				audience.addAll(values);
			}
			claims.put("aud", List.copyOf(audience));
		}
		var issuer = child(assertion, SAML_NS, "Issuer");
		if (issuer != null) claims.put("iss", issuer.getTextContent().trim());
		var authn = children(assertion, SAML_NS, "AuthnStatement");
		// IssueInstant is not evidence of a recent login, so only AuthnInstant is used
		if (!authn.isEmpty() && isNotBlank(authn.getFirst().getAttribute("AuthnInstant"))) {
			var authnInstant = instant(authn.getFirst().getAttribute("AuthnInstant"));
			// A future login time would stay fresh until it passes, only allow for clock skew
			if (authnInstant.isAfter(now.plus(AUTHN_CLOCK_SKEW))) throw new SamlException(Kind.INVALID, "AuthnInstant is in the future");
			claims.put("iat", authnInstant);
		}
		// Repeated attributes are aggregated, Name and FriendlyName are aliases of the same values
		var attributes = new LinkedHashMap<String, List<String>>();
		for (var statement : children(assertion, SAML_NS, "AttributeStatement")) {
			for (var attribute : children(statement, SAML_NS, "Attribute")) {
				var values = children(attribute, SAML_NS, "AttributeValue").stream()
					.map(v -> v.getTextContent().trim())
					.filter(v -> !v.isEmpty())
					.toList();
				for (var name : new LinkedHashSet<>(List.of(attribute.getAttribute("Name"), attribute.getAttribute("FriendlyName")))) {
					if (isNotBlank(name) && !RESERVED_CLAIMS.contains(name)) attributes.computeIfAbsent(name, k -> new ArrayList<>()).addAll(values);
				}
			}
		}
		attributes.forEach((name, values) -> claims.put(name, String.join(",", values)));
		if (isNotBlank(security.getVerifiedEmailClaim()) && !"true".equalsIgnoreCase(String.valueOf(claims.get(security.getVerifiedEmailClaim())))) {
			throw new SamlException(Kind.UNVERIFIED_EMAIL, "Email is not verified");
		}
		return new Claims(claims);
	}

	/**
	 * Confirmations are alternatives: at least one must be a bearer confirmation with its own NotOnOrAfter
	 * and within its time constraints, as required by the SAML Web Browser SSO profile.
	 * Other methods, such as holder-of-key, require proof this resource server cannot check.
	 */
	private static void bearerConfirmation(List<Element> confirmations, Instant now) {
		SamlException error = null;
		for (var confirmation : confirmations) {
			if (!BEARER.equals(confirmation.getAttribute("Method"))) continue;
			try {
				if (checkTimes(child(confirmation, SAML_NS, "SubjectConfirmationData"), now)) return;
				error = new SamlException(Kind.MALFORMED, "Bearer subject confirmation has no NotOnOrAfter");
			} catch (SamlException e) {
				error = e;
			}
		}
		throw error != null ? error : new SamlException(Kind.UNSUPPORTED, "No bearer subject confirmation");
	}

	/**
	 * Conditions that are not enforced must not be accepted.
	 * OneTimeUse cannot be honoured since the assertion is reused as a bearer token.
	 * ProxyRestriction only limits issuing new assertions, which this server does not do.
	 */
	private static void checkConditions(Element conditions) {
		if (conditions == null) return;
		for (var n = conditions.getFirstChild(); n != null; n = n.getNextSibling()) {
			if (!(n instanceof Element el)) continue;
			if (!SAML_NS.equals(el.getNamespaceURI())
				|| !Set.of("AudienceRestriction", "ProxyRestriction").contains(el.getLocalName())) {
				throw new SamlException(Kind.UNSUPPORTED, "Unsupported condition " + el.getLocalName());
			}
		}
	}

	/**
	 * @return true if the element has a NotOnOrAfter
	 */
	private static boolean checkTimes(Element el, Instant now) {
		if (el == null) return false;
		var notBefore = el.getAttribute("NotBefore");
		if (isNotBlank(notBefore) && now.isBefore(instant(notBefore))) throw new SamlException(Kind.INVALID, "Assertion used before NotBefore");
		var notOnOrAfter = el.getAttribute("NotOnOrAfter");
		if (isBlank(notOnOrAfter)) return false;
		if (!now.isBefore(instant(notOnOrAfter))) throw new SamlException(Kind.EXPIRED, "Assertion expired");
		return true;
	}

	private static void version(Element el) {
		if (!"2.0".equals(el.getAttribute("Version"))) throw new SamlException(Kind.UNSUPPORTED, "Unsupported SAML version " + el.getAttribute("Version"));
	}

	private static Instant instant(String value) {
		try {
			return Instant.parse(value.trim());
		} catch (DateTimeParseException e) {
			throw new SamlException(Kind.MALFORMED, "Invalid date " + value);
		}
	}

	/**
	 * Verify the enveloped signature directly inside el covers exactly el.
	 * Only the configured keys are trusted, KeyInfo in the signature is ignored.
	 */
	private static void verifySignature(Element el, List<PublicKey> keys) {
		var signatures = children(el, XMLSignature.XMLNS, "Signature");
		if (signatures.size() != 1) throw new SamlException(Kind.SIGNATURE, "Missing signature");
		var id = el.getAttribute("ID");
		if (isBlank(id)) throw new SamlException(Kind.MALFORMED, "Missing ID");
		var factory = XMLSignatureFactory.getInstance("DOM");
		XMLSignatureException error = null;
		for (var key : keys) {
			var ctx = new DOMValidateContext(key, signatures.getFirst());
			ctx.setProperty("org.jcp.xml.dsig.secureValidation", Boolean.TRUE);
			ctx.setIdAttributeNS(el, null, "ID");
			try {
				var signature = factory.unmarshalXMLSignature(ctx);
				if (!CANONICALIZATIONS.contains(signature.getSignedInfo().getCanonicalizationMethod().getAlgorithm())) {
					throw new SamlException(Kind.UNSUPPORTED, "Unsupported canonicalization");
				}
				var references = signature.getSignedInfo().getReferences();
				if (references.size() != 1) throw new SamlException(Kind.SIGNATURE, "Signature must have exactly one reference");
				checkReference((Reference) references.getFirst(), id);
				if (signature.validate(ctx)) return;
			} catch (MarshalException e) {
				throw new SamlException(Kind.MALFORMED, "Invalid signature", e);
			} catch (XMLSignatureException e) {
				// Keys of another size or type throw instead of failing: try the next certificate
				error = e;
			}
		}
		throw new SamlException(Kind.SIGNATURE, "Invalid signature", error);
	}

	private static void checkReference(Reference reference, String id) {
		if (!("#" + id).equals(reference.getURI())) throw new SamlException(Kind.SIGNATURE, "Signature does not reference the signed element");
		for (var t : reference.getTransforms()) {
			var alg = ((Transform) t).getAlgorithm();
			if (!Transform.ENVELOPED.equals(alg) && !CANONICALIZATIONS.contains(alg)) {
				throw new SamlException(Kind.UNSUPPORTED, "Unsupported transform " + alg);
			}
		}
	}

	/**
	 * Duplicate IDs allow signature wrapping attacks.
	 */
	private static void uniqueIds(Document doc) {
		var ids = new HashSet<String>();
		var all = doc.getElementsByTagNameNS("*", "*");
		for (var i = 0; i < all.getLength(); i++) {
			var el = (Element) all.item(i);
			if (el.hasAttributeNS(null, "ID") && !ids.add(el.getAttribute("ID"))) {
				throw new SamlException(Kind.MALFORMED, "Duplicate ID");
			}
		}
	}

	private static byte[] decode(String token) {
		try {
			var t = token.trim();
			return t.contains("-") || t.contains("_")
				? Base64.getUrlDecoder().decode(t)
				: Base64.getMimeDecoder().decode(t);
		} catch (IllegalArgumentException e) {
			throw new SamlException(Kind.MALFORMED, "Invalid base64", e);
		}
	}

	private static Document parse(byte[] xml) {
		try {
			var dbf = DocumentBuilderFactory.newInstance();
			dbf.setNamespaceAware(true);
			dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
			dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
			dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
			dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
			dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
			dbf.setXIncludeAware(false);
			dbf.setExpandEntityReferences(false);
			var builder = dbf.newDocumentBuilder();
			builder.setErrorHandler(new ErrorHandler() {
				public void warning(SAXParseException e) {}
				public void error(SAXParseException e) throws SAXParseException { throw e; }
				public void fatalError(SAXParseException e) throws SAXParseException { throw e; }
			});
			return builder.parse(new ByteArrayInputStream(xml));
		} catch (Exception e) {
			throw new SamlException(Kind.MALFORMED, "Invalid XML", e);
		}
	}

	private static boolean is(Element el, String ns, String name) {
		return ns.equals(el.getNamespaceURI()) && name.equals(el.getLocalName());
	}

	private static List<Element> children(Element parent, String ns, String name) {
		var result = new ArrayList<Element>();
		if (parent == null) return result;
		for (var n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
			if (n instanceof Element e && is(e, ns, name)) result.add(e);
		}
		return result;
	}

	private static Element child(Element parent, String ns, String name) {
		var result = children(parent, ns, name);
		if (result.size() > 1) throw new SamlException(Kind.MALFORMED, "Duplicate " + name);
		return result.isEmpty() ? null : result.getFirst();
	}

	enum Kind { MALFORMED, UNSUPPORTED, SIGNATURE, EXPIRED, AUDIENCE, UNVERIFIED_EMAIL, INVALID }

	static class SamlException extends RuntimeException {
		final Kind kind;

		SamlException(Kind kind, String message) {
			super(message);
			this.kind = kind;
		}

		SamlException(Kind kind, String message, Throwable cause) {
			super(message, cause);
			this.kind = kind;
		}
	}
}
