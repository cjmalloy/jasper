package jasper.security.jwt;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jasper.component.ConfigCache;
import jasper.config.Config.SecurityConfig;
import jasper.config.Props;
import jasper.management.SecurityMetersService;
import jasper.security.jwt.TokenProviderImplSaml.Kind;
import jasper.security.jwt.TokenProviderImplSaml.SamlException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.crypto.dsig.CanonicalizationMethod;
import javax.xml.crypto.dsig.DigestMethod;
import javax.xml.crypto.dsig.SignatureMethod;
import javax.xml.crypto.dsig.Transform;
import javax.xml.crypto.dsig.XMLSignature;
import javax.xml.crypto.dsig.XMLSignatureFactory;
import javax.xml.crypto.dsig.dom.DOMSignContext;
import javax.xml.crypto.dsig.spec.C14NMethodParameterSpec;
import javax.xml.crypto.dsig.spec.TransformParameterSpec;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static java.util.Collections.nCopies;
import static jasper.security.jwt.TokenProviderImplSaml.BEARER;
import static jasper.security.jwt.TokenProviderImplSaml.SAMLP_NS;
import static jasper.security.jwt.TokenProviderImplSaml.SAML_NS;
import static jasper.security.jwt.TokenProviderImplSaml.SUCCESS;
import static javax.xml.XMLConstants.XMLNS_ATTRIBUTE_NS_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TokenProviderImplSamlTest {

	static PrivateKey idpKey;
	static String idpCert;
	static PrivateKey otherKey;
	static String otherCert;

	SecurityConfig security;
	TokenProviderImplSaml tokenProvider;
	SimpleMeterRegistry meterRegistry;
	List<Consumer<String>> securityListeners;

	@BeforeAll
	static void keys(@TempDir Path dir) throws Exception {
		var idp = keyStore(dir, "idp", 2048);
		idpKey = (PrivateKey) idp.getKey("idp", "changeit".toCharArray());
		idpCert = pem((X509Certificate) idp.getCertificate("idp"));
		var other = keyStore(dir, "other", 3072);
		otherKey = (PrivateKey) other.getKey("other", "changeit".toCharArray());
		otherCert = pem((X509Certificate) other.getCertificate("other"));
	}

	static String pem(X509Certificate cert) throws Exception {
		return "-----BEGIN CERTIFICATE-----\n" + Base64.getMimeEncoder().encodeToString(cert.getEncoded()) + "\n-----END CERTIFICATE-----\n";
	}

	static KeyStore keyStore(Path dir, String alias, int size) throws Exception {
		var file = dir.resolve(alias + ".p12").toString();
		var keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
		var p = new ProcessBuilder(keytool, "-genkeypair", "-alias", alias, "-keyalg", "RSA", "-keysize", String.valueOf(size),
			"-dname", "CN=" + alias, "-validity", "2", "-storetype", "PKCS12", "-keystore", file,
			"-storepass", "changeit", "-keypass", "changeit").inheritIO().start();
		assertThat(p.waitFor()).isZero();
		var ks = KeyStore.getInstance("PKCS12");
		try (var in = new FileInputStream(file)) {
			ks.load(in, "changeit".toCharArray());
		}
		return ks;
	}

	@BeforeEach
	void setup() {
		security = new SecurityConfig();
		security.setMode("saml");
		security.setSamlCertificate(idpCert);
		security.setVerifiedEmailClaim("");
		var configs = mock(ConfigCache.class);
		when(configs.security(anyString())).thenReturn(security);
		when(configs.getUser(any())).thenReturn(null);
		securityListeners = new ArrayList<>();
		doAnswer(i -> securityListeners.add(i.getArgument(0))).when(configs).securityUpdate(any());
		meterRegistry = new SimpleMeterRegistry();
		tokenProvider = new TokenProviderImplSaml(new Props(), configs, new SecurityMetersService(meterRegistry));
	}

	void securityUpdated(String origin) {
		securityListeners.forEach(l -> l.accept(origin));
	}

	double invalidTokens() {
		return meterRegistry.find("security.authentication.invalid-tokens").counters().stream().mapToDouble(Counter::count).sum();
	}

	Document assertion(String id, String nameId, String audience, Instant notOnOrAfter) throws Exception {
		var dbf = DocumentBuilderFactory.newInstance();
		dbf.setNamespaceAware(true);
		var doc = dbf.newDocumentBuilder().newDocument();
		doc.appendChild(assertionElement(doc, id, nameId, audience, notOnOrAfter));
		return doc;
	}

	Element assertionElement(Document doc, String id, String nameId, String audience, Instant notOnOrAfter) {
		var a = doc.createElementNS(SAML_NS, "saml:Assertion");
		a.setAttributeNS(XMLNS_ATTRIBUTE_NS_URI, "xmlns:saml", SAML_NS);
		a.setAttribute("ID", id);
		a.setAttribute("Version", "2.0");
		a.setAttribute("IssueInstant", Instant.now().toString());
		append(doc, a, "Issuer", "https://idp.example.com");
		var subject = append(doc, a, "Subject", null);
		append(doc, subject, "NameID", nameId);
		var conditions = append(doc, a, "Conditions", null);
		conditions.setAttribute("NotOnOrAfter", notOnOrAfter.toString());
		if (audience != null) append(doc, append(doc, conditions, "AudienceRestriction", null), "Audience", audience);
		var authn = append(doc, a, "AuthnStatement", null);
		authn.setAttribute("AuthnInstant", Instant.now().toString());
		var attr = append(doc, append(doc, a, "AttributeStatement", null), "Attribute", null);
		attr.setAttribute("Name", "auth");
		append(doc, attr, "AttributeValue", "ROLE_USER");
		append(doc, attr, "AttributeValue", "ROLE_EDITOR");
		return a;
	}

	Element append(Document doc, Element parent, String name, String text) {
		var el = doc.createElementNS(SAML_NS, "saml:" + name);
		if (text != null) el.setTextContent(text);
		parent.appendChild(el);
		return el;
	}

	void sign(Element el, PrivateKey key) throws Exception {
		sign(el, key, 1);
	}

	void sign(Element el, PrivateKey key, int references) throws Exception {
		var f = XMLSignatureFactory.getInstance("DOM");
		var ref = f.newReference("#" + el.getAttribute("ID"), f.newDigestMethod(DigestMethod.SHA256, null),
			List.of(f.newTransform(Transform.ENVELOPED, (TransformParameterSpec) null),
				f.newTransform(CanonicalizationMethod.EXCLUSIVE, (TransformParameterSpec) null)), null, null);
		var si = f.newSignedInfo(f.newCanonicalizationMethod(CanonicalizationMethod.EXCLUSIVE, (C14NMethodParameterSpec) null),
			f.newSignatureMethod(SignatureMethod.RSA_SHA256, null), nCopies(references, ref));
		var ctx = new DOMSignContext(key, el, el.getFirstChild().getNextSibling());
		ctx.setIdAttributeNS(el, null, "ID");
		f.newXMLSignature(si, null).sign(ctx);
	}

	String encode(Document doc) throws Exception {
		var out = new ByteArrayOutputStream();
		TransformerFactory.newInstance().newTransformer().transform(new DOMSource(doc), new StreamResult(out));
		return Base64.getEncoder().encodeToString(out.toByteArray());
	}

	String signedAssertion(String nameId) throws Exception {
		var doc = assertion("a1", nameId, null, Instant.now().plusSeconds(300));
		sign(doc.getDocumentElement(), idpKey);
		return encode(doc);
	}

	@Test
	void testValidAssertion() throws Exception {
		var token = signedAssertion("alice@example.com");

		assertThat(tokenProvider.validateToken(token, "")).isTrue();
		var auth = (JwtAuthentication) tokenProvider.getAuthentication(token, "");
		assertThat(auth.getPrincipal()).isEqualTo("+user/alice");
		assertThat(auth.getClaims().getString("auth")).isEqualTo("ROLE_USER,ROLE_EDITOR");
		assertThat(auth.getClaims().getIssuedAt()).isNotNull();
		assertThat(auth.getAuthorities()).extracting("authority").contains("ROLE_USER", "ROLE_EDITOR");
	}

	@Test
	void testClaimSettings() throws Exception {
		security.setUsernameClaim("email");
		security.setAuthoritiesClaim("roles");
		security.setVerifiedEmailClaim("verified_email");
		var doc = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		var statement = (Element) doc.getElementsByTagNameNS(SAML_NS, "AttributeStatement").item(0);
		for (var a : List.of(List.of("email", "bob@example.com"), List.of("roles", "ROLE_MOD"), List.of("verified_email", "true"))) {
			var attr = append(doc, statement, "Attribute", null);
			attr.setAttribute("Name", a.get(0));
			append(doc, attr, "AttributeValue", a.get(1));
		}
		sign(doc.getDocumentElement(), idpKey);

		assertThat(tokenProvider.validateToken(encode(doc), "")).isTrue();
		var auth = tokenProvider.getAuthentication(encode(doc), "");
		assertThat(auth.getPrincipal()).isEqualTo("+user/bob");
		assertThat(auth.getAuthorities()).extracting("authority").contains("ROLE_MOD").doesNotContain("ROLE_EDITOR");
	}

	@Test
	void testUsernameAttribute() throws Exception {
		security.setUsernameClaim("uid");
		var doc = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		var statement = (Element) doc.getElementsByTagNameNS(SAML_NS, "AttributeStatement").item(0);
		var uid = append(doc, statement, "Attribute", null);
		uid.setAttribute("Name", "uid");
		append(doc, uid, "AttributeValue", "bob");
		sign(doc.getDocumentElement(), idpKey);

		assertThat(tokenProvider.getAuthentication(encode(doc), "").getPrincipal()).isEqualTo("+user/bob");
	}

	@Test
	void testUrlSafeBase64() throws Exception {
		var token = signedAssertion("alice").replace('+', '-').replace('/', '_').replace("=", "");

		assertThat(tokenProvider.validateToken(token, "")).isTrue();
	}

	@Test
	void testSignedResponse() throws Exception {
		var doc = assertion("a1", "bob", null, Instant.now().plusSeconds(300));
		var response = doc.createElementNS(SAMLP_NS, "samlp:Response");
		response.setAttributeNS(XMLNS_ATTRIBUTE_NS_URI, "xmlns:samlp", SAMLP_NS);
		response.setAttributeNS(XMLNS_ATTRIBUTE_NS_URI, "xmlns:saml", SAML_NS);
		response.setAttribute("ID", "r1");
		response.setAttribute("Version", "2.0");
		var issuer = doc.createElementNS(SAML_NS, "saml:Issuer");
		issuer.setTextContent("https://idp.example.com");
		response.appendChild(issuer);
		var status = doc.createElementNS(SAMLP_NS, "samlp:Status");
		var code = doc.createElementNS(SAMLP_NS, "samlp:StatusCode");
		code.setAttribute("Value", SUCCESS);
		status.appendChild(code);
		response.appendChild(status);
		response.appendChild(doc.replaceChild(response, doc.getDocumentElement()));
		sign(response, idpKey);

		assertThat(tokenProvider.validateToken(encode(doc), "")).isTrue();
		assertThat(tokenProvider.getAuthentication(encode(doc), "").getPrincipal()).isEqualTo("+user/bob");
	}

	@Test
	void testNoCertificate() throws Exception {
		security.setSamlCertificate("");

		assertThat(tokenProvider.validateToken(signedAssertion("alice"), "")).isFalse();
	}

	@Test
	void testUnsigned() throws Exception {
		assertThat(tokenProvider.validateToken(encode(assertion("a1", "alice", null, Instant.now().plusSeconds(300))), "")).isFalse();
	}

	@Test
	void testRotatedCertificates() throws Exception {
		security.setSamlCertificate(otherCert + idpCert);

		assertThat(tokenProvider.validateToken(signedAssertion("alice"), "")).isTrue();
	}

	@Test
	void testWrongKey() throws Exception {
		var doc = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		sign(doc.getDocumentElement(), otherKey);

		assertThat(tokenProvider.validateToken(encode(doc), "")).isFalse();
	}

	@Test
	void testTampered() throws Exception {
		var doc = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		sign(doc.getDocumentElement(), idpKey);
		doc.getElementsByTagNameNS(SAML_NS, "NameID").item(0).setTextContent("admin");

		assertThat(tokenProvider.validateToken(encode(doc), "")).isFalse();
	}

	@Test
	void testSignatureWrapping() throws Exception {
		var doc = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		var signed = doc.getDocumentElement();
		sign(signed, idpKey);
		var evil = assertionElement(doc, "evil", "admin", null, Instant.now().plusSeconds(300));
		var signature = signed.getElementsByTagNameNS("http://www.w3.org/2000/09/xmldsig#", "Signature").item(0);
		evil.insertBefore(signature, evil.getFirstChild().getNextSibling());
		evil.appendChild(doc.replaceChild(evil, signed));

		assertThat(tokenProvider.validateToken(encode(doc), "")).isFalse();
	}

	@Test
	void testDuplicateId() throws Exception {
		var doc = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		sign(doc.getDocumentElement(), idpKey);
		append(doc, doc.getDocumentElement(), "Advice", null).setAttribute("ID", "a1");

		assertThatThrownBy(() -> tokenProvider.verify(encode(doc), "", security)).hasMessage("Duplicate ID");
	}

	@Test
	void testUnsupportedTransform() throws Exception {
		var doc = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		sign(doc.getDocumentElement(), idpKey);
		((Element) doc.getElementsByTagNameNS(XMLSignature.XMLNS, "Transform").item(1)).setAttribute("Algorithm", Transform.BASE64);

		assertThatThrownBy(() -> tokenProvider.verify(encode(doc), "", security)).hasMessage("Unsupported transform " + Transform.BASE64);
	}

	@Test
	void testMultipleReferences() throws Exception {
		var doc = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		sign(doc.getDocumentElement(), idpKey, 2);

		assertThatThrownBy(() -> tokenProvider.verify(encode(doc), "", security)).hasMessage("Signature must have exactly one reference");
	}

	Element confirmation(Document doc, String method, Instant notOnOrAfter) {
		var subject = (Element) doc.getElementsByTagNameNS(SAML_NS, "Subject").item(0);
		var c = append(doc, subject, "SubjectConfirmation", null);
		c.setAttribute("Method", method);
		var data = append(doc, c, "SubjectConfirmationData", null);
		if (notOnOrAfter != null) data.setAttribute("NotOnOrAfter", notOnOrAfter.toString());
		return c;
	}

	Element confirmation(Document doc, String method, Instant notBefore, Instant notOnOrAfter) {
		var c = confirmation(doc, method, notOnOrAfter);
		((Element) c.getFirstChild()).setAttribute("NotBefore", notBefore.toString());
		return c;
	}

	Kind rejection(Document doc) throws Exception {
		sign(doc.getDocumentElement(), idpKey);
		var token = encode(doc);
		assertThat(tokenProvider.validateToken(token, "")).isFalse();
		try {
			tokenProvider.verify(token, "", security);
		} catch (SamlException e) {
			return e.kind;
		}
		throw new AssertionError("Assertion was accepted");
	}

	boolean accepted(Document doc) throws Exception {
		sign(doc.getDocumentElement(), idpKey);
		return tokenProvider.validateToken(encode(doc), "");
	}

	@Test
	void testConditionsNotBefore() throws Exception {
		var future = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		((Element) future.getElementsByTagNameNS(SAML_NS, "Conditions").item(0)).setAttribute("NotBefore", Instant.now().plusSeconds(60).toString());
		var past = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		((Element) past.getElementsByTagNameNS(SAML_NS, "Conditions").item(0)).setAttribute("NotBefore", Instant.now().minusSeconds(60).toString());
		var invalid = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		((Element) invalid.getElementsByTagNameNS(SAML_NS, "Conditions").item(0)).setAttribute("NotBefore", "tomorrow");

		assertThat(rejection(future)).isEqualTo(Kind.INVALID);
		assertThat(accepted(past)).isTrue();
		assertThat(rejection(invalid)).isEqualTo(Kind.MALFORMED);
	}

	@Test
	void testConditionsNotBeforeEnforcedWithBearerConfirmation() throws Exception {
		var doc = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		((Element) doc.getElementsByTagNameNS(SAML_NS, "Conditions").item(0)).setAttribute("NotBefore", Instant.now().plusSeconds(60).toString());
		confirmation(doc, BEARER, Instant.now().plusSeconds(300));

		assertThat(rejection(doc)).isEqualTo(Kind.INVALID);
	}

	@Test
	void testBearerConfirmationNotBefore() throws Exception {
		var future = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		confirmation(future, BEARER, Instant.now().plusSeconds(60), Instant.now().plusSeconds(300));
		var past = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		confirmation(past, BEARER, Instant.now().minusSeconds(60), Instant.now().plusSeconds(300));
		var alternative = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		confirmation(alternative, BEARER, Instant.now().plusSeconds(60), Instant.now().plusSeconds(300));
		confirmation(alternative, BEARER, Instant.now().plusSeconds(300));

		assertThat(rejection(future)).isEqualTo(Kind.INVALID);
		assertThat(accepted(past)).isTrue();
		assertThat(accepted(alternative)).isTrue();
	}

	@Test
	void testAlternativeBearerConfirmations() throws Exception {
		var validFirst = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		confirmation(validFirst, BEARER, Instant.now().plusSeconds(300));
		confirmation(validFirst, BEARER, Instant.now().minusSeconds(1));
		var mixed = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		confirmation(mixed, "urn:oasis:names:tc:SAML:2.0:cm:holder-of-key", Instant.now().minusSeconds(1));
		confirmation(mixed, BEARER, Instant.now().plusSeconds(300));
		confirmation(mixed, "urn:oasis:names:tc:SAML:2.0:cm:sender-vouches", null);
		var hokOnlyValid = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		confirmation(hokOnlyValid, "urn:oasis:names:tc:SAML:2.0:cm:holder-of-key", Instant.now().plusSeconds(300));
		confirmation(hokOnlyValid, BEARER, Instant.now().minusSeconds(1));
		var noBearer = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		confirmation(noBearer, "urn:oasis:names:tc:SAML:2.0:cm:holder-of-key", Instant.now().plusSeconds(300));
		confirmation(noBearer, "urn:oasis:names:tc:SAML:2.0:cm:sender-vouches", Instant.now().plusSeconds(300));
		var allInvalid = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		confirmation(allInvalid, BEARER, Instant.now().plusSeconds(60), Instant.now().plusSeconds(300));
		confirmation(allInvalid, BEARER, null);
		confirmation(allInvalid, BEARER, Instant.now().minusSeconds(1));

		assertThat(accepted(validFirst)).isTrue();
		assertThat(accepted(mixed)).isTrue();
		assertThat(rejection(hokOnlyValid)).isEqualTo(Kind.EXPIRED);
		assertThat(rejection(noBearer)).isEqualTo(Kind.UNSUPPORTED);
		assertThat(rejection(allInvalid)).isEqualTo(Kind.EXPIRED);
	}

	@Test
	void testSubjectConfirmation() throws Exception {
		var hok = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		confirmation(hok, "urn:oasis:names:tc:SAML:2.0:cm:holder-of-key", Instant.now().plusSeconds(300));
		sign(hok.getDocumentElement(), idpKey);
		var bearer = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		confirmation(bearer, BEARER, Instant.now().minusSeconds(1));
		confirmation(bearer, BEARER, Instant.now().plusSeconds(300));
		sign(bearer.getDocumentElement(), idpKey);
		var expired = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		confirmation(expired, BEARER, Instant.now().minusSeconds(1));
		sign(expired.getDocumentElement(), idpKey);

		assertThat(tokenProvider.validateToken(encode(hok), "")).isFalse();
		assertThat(tokenProvider.validateToken(encode(bearer), "")).isTrue();
		assertThat(tokenProvider.validateToken(encode(expired), "")).isFalse();
	}

	@Test
	void testBearerConfirmationRequiresExpiry() throws Exception {
		var missing = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		confirmation(missing, BEARER, null);
		sign(missing.getDocumentElement(), idpKey);
		var ordered = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		((Element) ordered.getElementsByTagNameNS(SAML_NS, "Conditions").item(0)).removeAttribute("NotOnOrAfter");
		confirmation(ordered, BEARER, null);
		confirmation(ordered, BEARER, Instant.now().plusSeconds(300));
		sign(ordered.getDocumentElement(), idpKey);

		assertThat(tokenProvider.validateToken(encode(missing), "")).isFalse();
		assertThat(tokenProvider.validateToken(encode(ordered), "")).isTrue();
	}

	@Test
	void testUnsupportedConditions() throws Exception {
		for (var name : List.of("OneTimeUse", "Condition")) {
			var doc = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
			append(doc, (Element) doc.getElementsByTagNameNS(SAML_NS, "Conditions").item(0), name, null);
			sign(doc.getDocumentElement(), idpKey);

			assertThat(tokenProvider.validateToken(encode(doc), "")).isFalse();
		}
	}

	@Test
	void testNoAuthnStatement() throws Exception {
		var doc = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		var authn = doc.getElementsByTagNameNS(SAML_NS, "AuthnStatement").item(0);
		authn.getParentNode().removeChild(authn);
		sign(doc.getDocumentElement(), idpKey);

		var auth = (JwtAuthentication) tokenProvider.getAuthentication(encode(doc), "");
		assertThat(auth.getClaims().getIssuedAt()).isNull();
	}

	@Test
	void testExpired() throws Exception {
		var doc = assertion("a1", "alice", null, Instant.now().minusSeconds(1));
		sign(doc.getDocumentElement(), idpKey);

		assertThat(tokenProvider.validateToken(encode(doc), "")).isFalse();
	}

	@Test
	void testAudience() throws Exception {
		security.setClientId("jasper");
		var doc = assertion("a1", "alice", "jasper", Instant.now().plusSeconds(300));
		sign(doc.getDocumentElement(), idpKey);
		var wrong = assertion("a1", "alice", "other", Instant.now().plusSeconds(300));
		sign(wrong.getDocumentElement(), idpKey);

		assertThat(tokenProvider.validateToken(encode(doc), "")).isTrue();
		assertThat(tokenProvider.validateToken(encode(wrong), "")).isFalse();
		assertThat(tokenProvider.validateToken(signedAssertion("alice"), "")).isFalse();
	}

	@Test
	void testUnverifiedEmail() throws Exception {
		security.setVerifiedEmailClaim("verified_email");

		assertThat(tokenProvider.validateToken(signedAssertion("alice"), "")).isFalse();
	}

	@Test
	void testDoctypeRejected() {
		var xml = "<?xml version=\"1.0\"?><!DOCTYPE a [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><a>&x;</a>";

		assertThat(tokenProvider.validateToken(Base64.getEncoder().encodeToString(xml.getBytes()), "")).isFalse();
	}

	SecurityConfig idp(String tag, String cert) {
		return new SecurityConfig().withIdp(tag).withMode("saml").withSamlCertificate(cert).withVerifiedEmailClaim("");
	}

	@Test
	void testMultipleIdentityProviders() throws Exception {
		security.setMode("");
		var configs = tokenProvider.configs;
		when(configs.identityProviders(anyString())).thenReturn(List.of(
			idp("_config/security/a", idpCert),
			idp("_config/security/b", otherCert).withAuthoritiesClaim("none")));
		var other = assertion("a1", "bob", null, Instant.now().plusSeconds(300));
		sign(other.getDocumentElement(), otherKey);

		var a = (JwtAuthentication) tokenProvider.getAuthentication(signedAssertion("alice"), "");
		var b = (JwtAuthentication) tokenProvider.getAuthentication(encode(other), "");

		assertThat(a.getPrincipal()).isEqualTo("+user/alice");
		assertThat(a.getSecurity().getIdp()).isEqualTo("_config/security/a");
		assertThat(a.getAuthorities()).extracting("authority").contains("ROLE_EDITOR");
		assertThat(b.getPrincipal()).isEqualTo("+user/bob");
		assertThat(b.getSecurity().getIdp()).isEqualTo("_config/security/b");
		assertThat(b.getAuthorities()).extracting("authority").doesNotContain("ROLE_EDITOR");
	}

	@Test
	void testJwtAndSamlIdentityProviders() throws Exception {
		var secret = "jwt-secret-jwt-secret-jwt-secret-jwt-secret-jwt-secret-jwt-secret!";
		security.setMode("jwt");
		security.setSecret(secret);
		var configs = tokenProvider.configs;
		when(configs.identityProviders(anyString())).thenReturn(List.of(idp("_config/security/saml", idpCert)));
		var jwtProvider = new TokenProviderImpl(new Props(), configs, new SecurityMetersService(new SimpleMeterRegistry()), null);
		var tokenProviders = new TokenProviderImplSwitch(jwtProvider, tokenProvider);
		var claims = new JWTClaimsSet.Builder().subject("carol").expirationTime(new Date(System.currentTimeMillis() + 60_000)).build();
		var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS512), claims);
		jwt.sign(new MACSigner(secret.getBytes()));

		assertThat(tokenProviders.validateToken(jwt.serialize(), "")).isTrue();
		assertThat(tokenProviders.getAuthentication(jwt.serialize(), "").getPrincipal()).isEqualTo("+user/carol");
		assertThat(tokenProviders.validateToken(signedAssertion("alice"), "")).isTrue();
		var saml = (JwtAuthentication) tokenProviders.getAuthentication(signedAssertion("alice"), "");
		assertThat(saml.getPrincipal()).isEqualTo("+user/alice");
		assertThat(saml.getSecurity().getIdp()).isEqualTo("_config/security/saml");
		assertThat(tokenProviders.validateToken(encode(assertion("a1", "alice", null, Instant.now().plusSeconds(300))), "")).isFalse();
	}

	@Test
	void testSwitchRoutesByOrigin() throws Exception {
		var secret = "jwt-secret-jwt-secret-jwt-secret-jwt-secret-jwt-secret-jwt-secret!";
		var jwtSecurity = new SecurityConfig().withMode("jwt").withSecret(secret).withVerifiedEmailClaim("");
		var configs = tokenProvider.configs;
		when(configs.security("@jwt")).thenReturn(jwtSecurity);
		var jwtProvider = new TokenProviderImpl(new Props(), configs, new SecurityMetersService(new SimpleMeterRegistry()), null);
		var tokenProviders = new TokenProviderImplSwitch(jwtProvider, tokenProvider);
		var claims = new JWTClaimsSet.Builder().subject("carol").expirationTime(new Date(System.currentTimeMillis() + 60_000)).build();
		var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS512), claims);
		jwt.sign(new MACSigner(secret.getBytes()));
		var saml = signedAssertion("alice");

		assertThat(tokenProviders.validateToken(jwt.serialize(), "@jwt")).isTrue();
		assertThat(tokenProviders.getAuthentication(jwt.serialize(), "@jwt").getPrincipal()).isEqualTo("+user/carol@jwt");
		assertThat(tokenProviders.validateToken(saml, "@jwt")).isFalse();
		assertThat(tokenProviders.validateToken(saml, "@saml")).isTrue();
		assertThat(tokenProviders.getAuthentication(saml, "@saml").getPrincipal()).isEqualTo("+user/alice@saml");
		assertThat(tokenProviders.validateToken(jwt.serialize(), "@saml")).isFalse();

		when(configs.security("@jwt")).thenReturn(jwtSecurity.withMode("saml").withSamlCertificate(idpCert));

		assertThat(tokenProviders.validateToken(jwt.serialize(), "@jwt")).isFalse();
		assertThat(tokenProviders.validateToken(saml, "@jwt")).isTrue();
		assertThat(tokenProviders.getAuthentication(saml, "@jwt").getPrincipal()).isEqualTo("+user/alice@jwt");
	}

	@Test
	void testRepeatedAttributes() throws Exception {
		var doc = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		var statement = (Element) doc.getElementsByTagNameNS(SAML_NS, "AttributeStatement").item(0);
		var first = (Element) statement.getFirstChild();
		first.setAttribute("FriendlyName", "auth");
		first.removeChild(first.getLastChild());
		var repeated = append(doc, statement, "Attribute", null);
		repeated.setAttribute("Name", "auth");
		append(doc, repeated, "AttributeValue", "ROLE_EDITOR");
		var other = append(doc, append(doc, doc.getDocumentElement(), "AttributeStatement", null), "Attribute", null);
		other.setAttribute("Name", "auth");
		append(doc, other, "AttributeValue", "ROLE_MOD");
		sign(doc.getDocumentElement(), idpKey);

		var auth = (JwtAuthentication) tokenProvider.getAuthentication(encode(doc), "");

		assertThat(auth.getClaims().getString("auth")).isEqualTo("ROLE_USER,ROLE_EDITOR,ROLE_MOD");
		assertThat(auth.getAuthorities()).extracting("authority").contains("ROLE_USER", "ROLE_EDITOR", "ROLE_MOD");
	}

	@Test
	void testSecurityUpdateRotatesCertificate() throws Exception {
		var token = signedAssertion("alice");
		var other = assertion("a1", "bob", null, Instant.now().plusSeconds(300));
		sign(other.getDocumentElement(), otherKey);
		assertThat(tokenProvider.validateToken(token, "")).isTrue();

		security.setSamlCertificate(otherCert);
		assertThat(tokenProvider.validateToken(token, "")).isTrue();
		securityUpdated("");

		assertThat(tokenProvider.validateToken(token, "")).isFalse();
		assertThat(tokenProvider.validateToken(encode(other), "")).isTrue();
	}

	@Test
	void testSecurityUpdateRemovesCertificate() throws Exception {
		var token = signedAssertion("alice");
		assertThat(tokenProvider.validateToken(token, "")).isTrue();

		security.setSamlCertificate("");
		securityUpdated("");

		assertThat(tokenProvider.validateToken(token, "")).isFalse();
		assertThat(tokenProvider.keys.get("_config/security")).isEmpty();
	}

	@Test
	void testSecurityUpdateEvictsSubOrigins() throws Exception {
		var token = signedAssertion("alice");
		assertThat(tokenProvider.validateToken(token, "@a.b")).isTrue();
		assertThat(tokenProvider.validateToken(token, "@ab")).isTrue();

		security.setSamlCertificate(otherCert);
		securityUpdated("@a");

		assertThat(tokenProvider.keys).containsOnlyKeys("_config/security@ab");
		assertThat(tokenProvider.validateToken(token, "@a.b")).isFalse();
	}

	@Test
	void testSecurityUpdateWhileBuildingKeysDropsThem() throws Exception {
		var building = new CountDownLatch(1);
		var rotated = new CountDownLatch(1);
		when(tokenProvider.configs.security("@race")).thenAnswer(i -> {
			building.countDown();
			rotated.await(5, TimeUnit.SECONDS);
			return security;
		});

		var request = new FutureTask<>(() -> tokenProvider.getKeys("@race", "_config/security"));
		new Thread(request).start();
		assertThat(building.await(5, TimeUnit.SECONDS)).isTrue();
		securityUpdated("@race");
		rotated.countDown();
		assertThat(request.get(5, TimeUnit.SECONDS)).isNotEmpty();

		assertThat(tokenProvider.keys).doesNotContainKey("_config/security@race");
	}

	@Test
	void testFallbackIdentityProviderNotCountedInvalid() throws Exception {
		security.setMode("");
		when(tokenProvider.configs.identityProviders(anyString())).thenReturn(List.of(
			idp("_config/security/a", otherCert),
			idp("_config/security/b", idpCert)));

		assertThat(tokenProvider.authenticateToken(signedAssertion("alice"), "").getPrincipal()).isEqualTo("+user/alice");
		assertThat(invalidTokens()).isZero();

		var unknown = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		sign(unknown.getDocumentElement(), otherKey);
		when(tokenProvider.configs.identityProviders(anyString())).thenReturn(List.of(
			idp("_config/security/a", idpCert),
			idp("_config/security/b", idpCert)));
		securityUpdated("");
		assertThat(tokenProvider.authenticateToken(encode(unknown), "")).isNull();
		assertThat(meterRegistry.get("security.authentication.invalid-tokens").tag("cause", "invalid-signature").counter().count()).isEqualTo(1);
		assertThat(invalidTokens()).isEqualTo(1);
	}

	@Test
	void testFutureAuthnInstant() throws Exception {
		var doc = assertion("a1", "alice", null, Instant.now().plusSeconds(3600));
		var authn = (Element) doc.getElementsByTagNameNS(SAML_NS, "AuthnStatement").item(0);
		authn.setAttribute("AuthnInstant", Instant.now().plusSeconds(30).toString());
		sign(doc.getDocumentElement(), idpKey);
		assertThat(tokenProvider.validateToken(encode(doc), "")).isTrue();

		doc = assertion("a1", "alice", null, Instant.now().plusSeconds(3600));
		authn = (Element) doc.getElementsByTagNameNS(SAML_NS, "AuthnStatement").item(0);
		authn.setAttribute("AuthnInstant", Instant.now().plusSeconds(1800).toString());
		sign(doc.getDocumentElement(), idpKey);
		assertThat(tokenProvider.validateToken(encode(doc), "")).isFalse();
	}

	@Test
	void testUnsupportedVersion() throws Exception {
		var doc = assertion("a1", "alice", null, Instant.now().plusSeconds(300));
		doc.getDocumentElement().setAttribute("Version", "1.0");
		sign(doc.getDocumentElement(), idpKey);

		assertThat(tokenProvider.validateToken(encode(doc), "")).isFalse();
		assertThatThrownBy(() -> tokenProvider.verify(encode(doc), "", security)).hasMessageContaining("Unsupported SAML version");
	}

	@Test
	void testUnsupportedResponseVersion() throws Exception {
		var doc = assertion("a1", "bob", null, Instant.now().plusSeconds(300));
		var response = doc.createElementNS(SAMLP_NS, "samlp:Response");
		response.setAttributeNS(XMLNS_ATTRIBUTE_NS_URI, "xmlns:samlp", SAMLP_NS);
		response.setAttributeNS(XMLNS_ATTRIBUTE_NS_URI, "xmlns:saml", SAML_NS);
		response.setAttribute("ID", "r1");
		var status = doc.createElementNS(SAMLP_NS, "samlp:Status");
		var code = doc.createElementNS(SAMLP_NS, "samlp:StatusCode");
		code.setAttribute("Value", SUCCESS);
		status.appendChild(code);
		response.appendChild(status);
		response.appendChild(doc.replaceChild(response, doc.getDocumentElement()));
		sign(response, idpKey);

		assertThat(tokenProvider.validateToken(encode(doc), "")).isFalse();
		assertThatThrownBy(() -> tokenProvider.verify(encode(doc), "", security)).hasMessageContaining("Unsupported SAML version");
	}

	@Test
	void testAudienceClaim() throws Exception {
		security.setClientId("jasper");
		var doc = assertion("a1", "alice", "jasper", Instant.now().plusSeconds(300));
		var restriction = (Element) doc.getElementsByTagNameNS(SAML_NS, "AudienceRestriction").item(0);
		append(doc, restriction, "Audience", "other");
		sign(doc.getDocumentElement(), idpKey);

		var auth = (JwtAuthentication) tokenProvider.getAuthentication(encode(doc), "");

		assertThat(auth.getClaims().get("aud")).isEqualTo(List.of("jasper", "other"));
	}
}
