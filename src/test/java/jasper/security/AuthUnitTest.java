package jasper.security;

import jasper.component.ConfigCache;
import jasper.component.ProfileManager;
import jasper.config.Config.SecurityConfig;
import jasper.config.Config.ServerConfig;
import jasper.config.Props;
import jasper.config.SecurityConfiguration;
import jasper.domain.Ref;
import jasper.domain.User;
import jasper.errors.NotFoundException;
import jasper.repository.RefRepository;
import jasper.repository.filter.RefFilter;
import jasper.repository.filter.TagFilter;
import jasper.security.jwt.Claims;
import jasper.security.jwt.JwtAuthentication;
import jasper.service.dto.ProfileDto;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static jasper.repository.spec.QualifiedTag.qt;
import static jasper.repository.spec.QualifiedTag.qtList;
import static jasper.repository.spec.QualifiedTag.selector;
import static jasper.security.AuthoritiesConstants.ADMIN;
import static jasper.security.AuthoritiesConstants.ANONYMOUS;
import static jasper.security.AuthoritiesConstants.BANNED;
import static jasper.security.AuthoritiesConstants.EDITOR;
import static jasper.security.AuthoritiesConstants.MOD;
import static jasper.security.AuthoritiesConstants.USER;
import static jasper.security.AuthoritiesConstants.VIEWER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class AuthUnitTest {

	RoleHierarchy roleHierarchy = new SecurityConfiguration().roleHierarchy();

	Auth getAuth(User user, String ...roles) {
		return getAuth(user.getOrigin(), user, roles);
	}

	Auth getAuth(String origin, User user, String ...roles) {
		user.setOrigin(origin);
		var a = new Auth(new Props(), new SecurityConfiguration().roleHierarchy(), configCache, null, Optional.empty());
		a.principal = user.getQualifiedTag();
		a.user = Optional.of(user);
		a.roles = getRoles(roles);
		a.origin = origin;
		a.refRepository = getRefRepo();
		return a;
	}

	ConfigCache configCache = getConfigs();
	ConfigCache getConfigs() {
		var root = new ServerConfig();
		var security = new SecurityConfig();
		var configCache = mock(ConfigCache.class);
		when(configCache.root()).thenReturn(root);
		when(configCache.security(anyString())).thenReturn(security);
		return configCache;
	}

	Set<String> getRoles(String ...roles) {
		if (roles.length == 0) roles = new String[]{ ANONYMOUS };
		var userAuthorities = Arrays.stream(roles)
			.map(SimpleGrantedAuthority::new)
			.collect(Collectors.toList());
		return AuthorityUtils.authorityListToSet(roleHierarchy.getReachableGrantedAuthorities(userAuthorities));
	}

	User getUser(String userTag, String ...tags) {
		var u = new User();
		var qt = qt(userTag);
		u.setTag(qt.tag);
		u.setOrigin(qt.origin);
		u.setReadAccess(new ArrayList<>(List.of(tags)));
		u.setWriteAccess(new ArrayList<>(List.of(tags)));
		u.setTagReadAccess(new ArrayList<>(List.of(tags)));
		u.setTagWriteAccess(new ArrayList<>(List.of(tags)));
		return u;
	}

	@Test
	void testGetUserFromAuthenticationDetails() {
		var expected = getUser("+user/test");
		var authentication = mock(Authentication.class);
		when(authentication.getDetails()).thenReturn(expected);
		var auth = new Auth(new Props(), roleHierarchy, configCache, getRefRepo(), Optional.empty());
		auth.authentication = authentication;

		assertThat(auth.getUser()).containsSame(expected);
	}

	@Test
	void testReadAccessClaimFromIdentityProvider() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);
		var claims = new Claims(Map.of("readAccess", "wrong", "groups", "+custom"));
		auth.authentication = new JwtAuthentication("+user/test", user, claims, List.of(),
			new SecurityConfig().withIdp("_config/security/saml").withReadAccessClaim("groups"));

		assertThat(auth.getReadAccess()).extracting(Object::toString).contains("+custom").doesNotContain("wrong");
	}

	Ref getRef(String ...tags) {
		var r = new Ref();
		r.setUrl("https://jasperkm.info/");
		r.setTags(new ArrayList<>(List.of(tags)));
		return r;
	}

	RefRepository getRefRepo(Ref ...refs) {
		var mock = mock(RefRepository.class);
		when(mock.findOneByUrlAndOrigin(anyString(), anyString()))
			.thenReturn(Optional.empty());
		for (var ref : refs) {
			when(mock.findOneByUrlAndOrigin(ref.getUrl(), ref.getOrigin()))
				.thenReturn(Optional.of(ref));
		}
		return mock;
	}

	ConfigCache getConfigCache(User ...users) {
		when(configCache.getUser(anyString()))
			.thenReturn(null);
		for (var user : users) {
			when(configCache.getUser(user.getQualifiedTag()))
				.thenReturn(user);
		}
		return configCache;
	}

	@Test
	void testResolveOrigin() {
		var props = new Props();
		props.setLocalOrigin("@local");

		assertThat(Auth.resolveOrigin(props, null)).isEqualTo("@local");
		assertThat(Auth.resolveOrigin(props, "")).isEqualTo("@local");
		assertThat(Auth.resolveOrigin(props, "@LOCAL.Tenant")).isEqualTo("@local.tenant");
		assertThat(Auth.resolveOrigin(props, "@other")).isEqualTo("@local");
		assertThat(Auth.resolveOrigin(props, "default")).isEqualTo("@local");
		assertThat(Auth.resolveOrigin(props, "not an origin")).isEqualTo("@local");
	}

	@Test
	void testResolveOrigin_DefaultLocalOrigin() {
		var props = new Props();

		assertThat(Auth.resolveOrigin(props, null)).isEqualTo("");
		assertThat(Auth.resolveOrigin(props, "default")).isEqualTo("");
		assertThat(Auth.resolveOrigin(props, "@tenant")).isEqualTo("@tenant");
	}

	@Test
	void testCanReadRef_Public() {
		var auth = getAuth(getUser("+user/test"));
		var ref = getRef("public");

		assertThat(auth.canReadRef(ref))
			.isTrue();
	}

	@Test
	void testCanReadRef_PublicRemote() {
		var auth = getAuth(getUser("+user/test"));
		var ref = getRef("public");
		ref.setOrigin("@other");

		assertThat(auth.canReadRef(ref))
			.isTrue();
	}

	@Test
	void testCanReadRef_NonPublicFailed() {
		var auth = getAuth(getUser("+user/test"));
		var ref = getRef();

		assertThat(auth.canReadRef(ref))
			.isFalse();
	}

	@Test
	void testCanReadRef_CustomOrigin() {
		var auth = getAuth(getUser("+user/test"));
		var ref = getRef("public");
		ref.setOrigin("@custom");

		assertThat(auth.canReadRef(ref))
			.isTrue();
	}

	@Test
	void testCanReadRef_CustomOriginFailed() {
		var auth = getAuth("@custom", getUser("+user/test"));
		var ref = getRef("public");

		assertThat(auth.canReadRef(ref))
			.isFalse();
	}

	@Test
	void testCanReadRef_RedirectedLogOwner() {
		var ref = getRef("internal", "+plugin/log", "user/alice");

		assertThat(getAuth(getUser("+user/alice"), USER).canReadRef(ref))
			.isTrue();
		assertThat(getAuth(getUser("_user/alice"), USER).canReadRef(ref))
			.isTrue();
		assertThat(getAuth(getUser("+user/bob"), USER).canReadRef(ref))
			.isFalse();
	}

	@Test
	void testCanReadRef_RemoteRef() {
		var auth = getAuth(getUser("+user/test"));
		var ref = getRef("public");
		ref.setOrigin("@remote");

		assertThat(auth.canReadRef(ref))
			.isTrue();
	}

	@Test
	void testCanReadRef_ReadAccess() {
		var user = getUser("+user/test");
		user.getReadAccess().add("+custom");
		var auth = getAuth(user, VIEWER);
		var ref = getRef("+custom");

		assertThat(auth.canReadRef(ref))
			.isTrue();
	}

	@Test
	void testCanReadRef_AuthReadAccess() {
		var auth = getAuth(getUser("+user/test"), VIEWER);
		auth.readAccess = List.of(selector("+custom"));
		var ref = getRef("+custom");

		assertThat(auth.canReadRef(ref))
			.isTrue();
	}

	@Test
	void testCanReadRef_AuthReadAccessRemote() {
		var auth = getAuth(getUser("+user/test"), VIEWER);
		auth.readAccess = List.of(selector("+custom"));
		var ref = getRef("+custom");
		ref.setOrigin("@remote");

		assertThat(auth.canReadRef(ref))
			.isTrue();
	}

	@Test
	void testCanReadRef_AuthReadAccessRemoteFailed() {
		var auth = getAuth("@other", getUser("+user/test"), VIEWER);
		auth.readAccess = List.of(selector("+custom"));
		var ref = getRef("+custom");
		ref.setOrigin("@remote");

		assertThat(auth.canReadRef(ref))
			.isFalse();
	}

	@Test
	void testCanReadRef_ProtectedUserTagReadsPublicTag() {
		var auth = getAuth(getUser("+user/alice"), VIEWER);
		var ref = getRef("user/alice");

		assertThat(auth.canReadRef(ref))
			.isTrue();
	}

	@Test
	void testCanReadRef_PrivateUserTagReadsPublicTag() {
		var auth = getAuth(getUser("_user/alice"), VIEWER);
		var ref = getRef("user/alice");

		assertThat(auth.canReadRef(ref))
			.isTrue();
	}

	@Test
	void testCanReadRef_WriteAccessFailed() {
		var user = getUser("+user/test");
		user.getWriteAccess().add("+custom");
		var auth = getAuth(user, VIEWER);
		var ref = getRef("+custom");

		assertThat(auth.canReadRef(ref))
			.isFalse();
	}

	@Test
	void testCanReadRef_TagReadAccessFailed() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("+custom");
		var auth = getAuth(user, VIEWER);
		var ref = getRef("+custom");

		assertThat(auth.canReadRef(ref))
			.isFalse();
	}

	@Test
	void testCanReadRef_TagWriteAccessFailed() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+custom");
		var auth = getAuth(user, VIEWER);
		var ref = getRef("+custom");

		assertThat(auth.canReadRef(ref))
			.isFalse();
	}

	@Test
	void testCanWriteRef_WriteAccess() {
		var user = getUser("+user/test");
		user.getWriteAccess().add("+custom");
		var auth = getAuth(user, USER);
		var ref = getRef("+custom");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(ref))
			.isTrue();
	}

	@Test
	void testCanWriteRef_PublicTagWriteAccessFailed() {
		var user = getUser("+user/test");
		user.getWriteAccess().add("+custom");
		var auth = getAuth(user, USER);
		var ref = getRef("custom");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(ref))
			.isFalse();
	}

	@Test
	void testCanWriteRef_UserTag() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);
		var ref = getRef("+user/test");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(ref))
			.isTrue();
	}

	@Test
	void testCanWriteRef_PublicUserUrl() {
		var auth = getAuth(getUser("+user/test"), USER);

		assertThat(auth.canWriteRef("tag:/user/test?url=https://jasperkm.info/", ""))
			.isTrue();
	}

	@Test
	void testCanWriteRef_RemoteFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);
		var ref = getRef("+user/test");
		ref.setOrigin("@remote");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(ref))
			.isFalse();
	}

	@Test
	void testCanWriteRef_PrivateUserTag() {
		var user = getUser("_user/test");
		var auth = getAuth(user, USER);
		var ref = getRef("_user/test");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(ref))
			.isTrue();
	}

	@Test
	void testCanWriteRef_PublicUserTagWriteAccessFailed() {
		var user = getUser("+user/test");
		user.getWriteAccess().add("_user/test");
		var auth = getAuth(user, USER);
		var ref = getRef("user/test");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(ref))
			.isFalse();
	}

	@Test
	void testCanWriteRef_PublicUserTagWithOtherWriteAccess() {
		var user = getUser("+user/test");
		user.getWriteAccess().addAll(List.of("_user/test", "+custom"));
		var auth = getAuth(user, USER);
		var ref = getRef("user/test", "+custom");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(ref))
			.isTrue();
	}

	@Test
	void testCanWriteRef_ReadAccessFailed() {
		var user = getUser("+user/test");
		user.getReadAccess().add("+custom");
		var auth = getAuth(user, USER);
		var ref = getRef("+custom");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(ref))
			.isFalse();
	}

	@Test
	void testCanWriteRef_TagReadAccessFailed() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("+custom");
		var auth = getAuth(user, USER);
		var ref = getRef("+custom");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(ref))
			.isFalse();
	}

	@Test
	void testCanWriteRef_TagWriteAccessFailed() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+custom");
		var auth = getAuth(user, USER);
		var ref = getRef("+custom");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(ref))
			.isFalse();
	}

	@Test
	void testCanWriteRef_LockedFailed() {
		var user = getUser("+user/test");
		user.getWriteAccess().add("+custom");
		var auth = getAuth(user, USER);
		var ref = getRef("+custom", "locked");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(ref))
			.isFalse();
	}

	@Test
	void testCanWriteRef_AddPublic() {
		var user = getUser("+user/test");
		user.getWriteAccess().add("+custom");
		var auth = getAuth(user, USER);
		var ref = getRef("+custom");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(getRef("+custom", "new")))
			.isTrue();
	}

	@Test
	void testCanWriteRef_AddProtectedFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);
		var ref = getRef("+user/test");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(getRef("+user/test", "+custom")))
			.isFalse();
	}

	@Test
	void testCanWriteRef_AllowExistingProtected() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);
		var ref = getRef("+user/test", "+custom");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(getRef("+user/test", "+custom", "new")))
			.isTrue();
	}

	@Test
	void testCanWriteRef_AddPrivateFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);
		var ref = getRef("+user/test");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(getRef("+user/test", "_custom")))
			.isFalse();
	}

	@Test
	void testCanWriteRef_AllowExistingPrivate() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);
		var ref = getRef("+user/test", "_custom");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canWriteRef(getRef("+user/test", "_custom", "new")))
			.isTrue();
	}

	@Test
	void testCanAddTag_Public() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.canAddTag("custom"))
			.isTrue();
	}

	@Test
	void testCanAddTag_PublicUserTag() {
		var auth = getAuth(getUser("+user/test"), USER);

		assertThat(auth.canAddTag("user/other"))
			.isTrue();
	}

	@Test
	void testCanAddTag_PrivateFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.canAddTag("_custom"))
			.isFalse();
	}

	@Test
	void testCanAddTag_PrivateTagReadAccess() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("_custom");
		var auth = getAuth(user, USER);

		assertThat(auth.canAddTag("_custom"))
			.isTrue();
	}

	@Test
	void testCanAddTag_PrivateTagWriteAccessFailed() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("_custom");
		var auth = getAuth(user, USER);

		assertThat(auth.canAddTag("_custom"))
			.isFalse();
	}

	@Test
	void testCanAddTag_ProtectedTagReadAccess() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("+custom");
		var auth = getAuth(user, USER);

		assertThat(auth.canAddTag("+custom"))
			.isTrue();
	}

	@Test
	void testCanAddTag_ProtectedTagWriteAccessFailed() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+custom");
		var auth = getAuth(user, USER);

		assertThat(auth.canAddTag("+custom"))
			.isFalse();
	}

	@Test
	void testCanAddTag_UserTag() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.canAddTag("+user/test"))
			.isTrue();
	}

	@Test
	void testCanAddTag_PrivateUserTag() {
		var user = getUser("_user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.canAddTag("_user/test"))
			.isTrue();
	}

	@Test
	void testCanTag_Public() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("custom");
		var auth = getAuth(user, USER);
		var ref = getRef("+user/test");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canTag("custom", ref.getUrl(), ref.getOrigin()))
			.isTrue();
	}

	@Test
	void testCanTag_PublicRemoteFailed() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("custom");
		var auth = getAuth(user, USER);
		var ref = getRef("+user/test");
		ref.setOrigin("@remote");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canTag("custom", ref.getUrl(), ref.getOrigin()))
			.isFalse();
	}

	@Test
	void testCanTag_PublicRemotePermissionFailed() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("custom@remote");
		var auth = getAuth(user, USER);
		var ref = getRef("+user/test");
		ref.setOrigin("@remote");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canTag("custom", ref.getUrl(), ref.getOrigin()))
			.isFalse();
	}

	@Test
	void testCanTag_PublicFailed() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("custom");
		var auth = getAuth(user, USER);
		var ref = getRef();
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canTag("custom", ref.getUrl(), ref.getOrigin()))
			.isFalse();
	}

	@Test
	void testCanTag_Protected() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("+custom");
		var auth = getAuth(user, USER);
		var ref = getRef("+user/test");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canTag("+custom", ref.getUrl(), ref.getOrigin()))
			.isTrue();
	}

	@Test
	void testCanTag_Private() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("_custom");
		var auth = getAuth(user, USER);
		var ref = getRef("+user/test");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canTag("_custom", ref.getUrl(), ref.getOrigin()))
			.isTrue();
	}

	@Test
	void testCanTag_PrivateFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);
		var ref = getRef("+user/test");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canTag("_custom", ref.getUrl(), ref.getOrigin()))
			.isFalse();
	}

	@Test
	void testCanTag_EditorPublic() {
		var user = getUser("+user/test");
		var auth = getAuth(user, EDITOR);
		var ref = getRef("public");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canTag("custom", ref.getUrl(), ref.getOrigin()))
			.isTrue();
	}

	@Test
	void testCanTag_EditorMakePublicFailed() {
		var user = getUser("+user/test");
		user.getReadAccess().add("custom");
		var auth = getAuth(user, EDITOR);
		var ref = getRef("custom");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canTag("public", ref.getUrl(), ref.getOrigin()))
			.isFalse();
	}

	@Test
	void testCanTag_EditorMakeLockedFailed() {
		var user = getUser("+user/test");
		user.getReadAccess().add("custom");
		var auth = getAuth(user, EDITOR);
		var ref = getRef("custom");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canTag("locked", ref.getUrl(), ref.getOrigin()))
			.isFalse();
	}

	@Test
	void testCanTag_EditorProtectedFailed() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("+custom");
		var auth = getAuth(user, EDITOR);
		var ref = getRef("custom");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canTag("locked", ref.getUrl(), ref.getOrigin()))
			.isFalse();
	}

	@Test
	void testCanReadTag_Public() {
		var user = getUser("+user/test");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadTag("custom"))
			.isTrue();
	}

	@Test
	void testCanReadTag_PublicRemote() {
		var user = getUser("+user/test");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadTag("custom@remote"))
			.isTrue();
	}

	@Test
	void testCanReadTag_Protected() {
		var user = getUser("+user/test");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadTag("+custom"))
			.isTrue();
	}

	@Test
	void testCanReadTag_Private() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("_custom");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadTag("_custom"))
			.isTrue();
	}

	@Test
	void testCanReadTag_PrivateFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadTag("_custom"))
			.isFalse();
	}

	@Test
	void testCanReadTag_UserTag() {
		var user = getUser("_user/test");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadTag("_user/test"))
			.isTrue();
	}

	@Test
	void testCanWriteTag_Public() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("custom");
		var auth = getAuth(user, USER);

		assertThat(auth.canWriteTag("custom"))
			.isTrue();
	}

	@Test
	void testCanWriteTag_PublicFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.canWriteTag("custom"))
			.isFalse();
	}

	@Test
	void testCanWriteTag_PublicEditor() {
		var user = getUser("+user/test");
		var auth = getAuth(user, EDITOR);

		assertThat(auth.canWriteTag("custom"))
			.isTrue();
	}

	@Test
	void testCanWriteTag_Protected() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+custom");
		var auth = getAuth(user, USER);

		assertThat(auth.canWriteTag("+custom"))
			.isTrue();
	}

	@Test
	void testCanWriteTag_ProtectedFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.canWriteTag("+custom"))
			.isFalse();
	}

	@Test
	void testCanWriteTag_Private() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("_custom");
		var auth = getAuth(user, USER);

		assertThat(auth.canWriteTag("_custom"))
			.isTrue();
	}

	@Test
	void testCanWriteTag_PrivateFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.canWriteTag("_custom"))
			.isFalse();
	}

	@Test
	void testCanWriteTag_UserTag() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.canWriteTag("+user/test"))
			.isTrue();
	}

	@Test
	void testIsUser_ProtectedUserTag() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.isUser(qt("+user/test")))
			.isTrue();
	}

	@Test
	void testIsUser_PrivateUserTag() {
		var user = getUser("_user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.isUser(qt("_user/test")))
			.isTrue();
	}

	@Test
	void testIsUser_PublicTag_NotOwned() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		// A user +user/test should NOT own the public tag user/test
		assertThat(auth.isUser(qt("user/test")))
			.isFalse();
	}

	@Test
	void testCanWriteRef_PublicUserTagMatch_Denied() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);
		var ref = Ref.from("https://example.com", "", "user/test");
		auth.refRepository = getRefRepo(ref);

		// User +user/test should NOT be able to write to a Ref
		// just because it has the public tag 'user/test'
		assertThat(auth.canWriteRef(ref.getUrl(), ref.getOrigin()))
			.isFalse();
	}

	@Test
	void testCanReadQuery_Public() {
		var user = getUser("+user/test");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadQuery(() -> "custom"))
			.isTrue();
	}

	@Test
	void testCanReadQuery_Protected() {
		var user = getUser("+user/test");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadQuery(() -> "+custom"))
			.isTrue();
	}

	@Test
	void testCanReadQuery_Private() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("_custom");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadQuery(() -> "_custom"))
			.isTrue();
	}

	@Test
	void testCanReadQuery_UserTag() {
		var user = getUser("_user/test");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadQuery(() -> "_user/test"))
			.isTrue();
	}

	@Test
	void testCanReadQuery_PrivateFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.canReadQuery(() -> "_custom"))
			.isFalse();
	}

	@Test
	void testCanReadQuery_TagValuePublic() {
		var user = getUser("+user/test");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("tags->custom/progress:num/after/50")).build()))
			.isTrue();
	}

	@Test
	void testCanReadQuery_TagValuePrivate() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("_custom");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("tags->_custom/progress:num/before/50")).build()))
			.isTrue();
	}

	@Test
	void testCanReadQuery_TagValueUserTag() {
		var user = getUser("_user/test");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("tags->_user/test:num/after/50")).build()))
			.isTrue();
	}

	@Test
	void testCanReadQuery_TagValueAfterPrivateFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("tags->_custom/progress:num/after/50")).build()))
			.isFalse();
	}

	@Test
	void testCanReadQuery_TagValueBeforePrivateFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.canReadQuery(RefFilter.builder().query("custom").filter(List.of("tags->_custom/progress/before/50")).build()))
			.isFalse();
	}

	@Test
	void testCanReadQuery_PluginValuePublic() {
		var user = getUser("+user/test");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("plugins->plugin/test->size:num/after/50")).build()))
			.isTrue();
	}

	@Test
	void testCanReadQuery_PluginValuePrivate() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("_plugin/secret");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("plugins->_plugin/secret->size:num/before/50")).build()))
			.isTrue();
	}

	@Test
	void testCanReadQuery_PluginValuePrivateFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("plugins->_plugin/secret->size:num/after/50")).build()))
			.isFalse();
		assertThat(auth.canReadQuery(RefFilter.builder().query("custom").filter(List.of("plugins->_plugin/secret->name/before/a")).build()))
			.isFalse();
		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("plugins->_plugin/secret:num/after/50")).build()))
			.isFalse();
		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("plugins->_plugin/secret/after/a")).build()))
			.isFalse();
	}

	@Test
	void testCanReadQuery_PluginResponsePrivate() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("_plugin/secret");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->plugins->_plugin/secret/after/0")).build())).isTrue();
		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->plugins->_plugin/secret/equals/0")).build())).isTrue();
		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->remotePlugins->_plugin/secret/after/0")).build())).isTrue();
	}

	@Test
	void testCanReadQuery_PluginResponsePrivateFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->plugins->plugin/comment/after/0")).build())).isTrue();
		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->remotePlugins->plugin/comment/after/0")).build())).isTrue();
		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->plugins->_plugin/secret/after/0")).build())).isFalse();
		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->plugins->_plugin/secret/equals/0")).build())).isFalse();
		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->remotePlugins->_plugin/secret/after/0")).build())).isFalse();
		assertThat(auth.canReadQuery(RefFilter.builder().query("custom").filter(List.of("metadata->remotePlugins->plugin/comment/after/0", "metadata->remotePlugins->_plugin/secret/after/0")).build())).isFalse();
	}

	@Test
	void testCanReadQuery_ResponseCountPrivate() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("_plugin/secret");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->plugins->_plugin/secret/after/10")).build())).isTrue();
		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->remotePlugins->_plugin/secret:num/before/10")).build())).isTrue();
	}

	@Test
	void testCanReadQuery_ResponseCountPrivateFailed() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->remotePlugins->plugin/user/read/after/10")).build())).isTrue();
		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->plugins->_plugin/secret/after/10")).build())).isFalse();
		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->remotePlugins->_plugin/secret:num/before/10")).build())).isFalse();
	}

	@Test
	void testCanReadQuery_ResponseCountPrivateMod() {
		var user = getUser("+user/test");
		var auth = getAuth(user, MOD);

		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->plugins->_plugin/secret/after/10")).build())).isTrue();
		assertThat(auth.canReadQuery(RefFilter.builder().filter(List.of("metadata->plugins->_plugin/secret/after/0")).build())).isTrue();
	}

	@Test
	void testCanFilterUsers() {
		var auth = getAuth(getUser("+user/test"), USER);

		assertThat(auth.canFilterUsers(TagFilter.builder().build())).isTrue();
		assertThat(auth.canFilterUsers(TagFilter.builder().filter(List.of("external->ids:len/after/0")).build())).isFalse();
		assertThat(auth.canFilterUsers(TagFilter.builder().filter(List.of("external->ids:len/before/0")).build())).isFalse();
		assertThat(getAuth(getUser("+user/test"), MOD).canFilterUsers(TagFilter.builder().filter(List.of("external->ids:len/after/0")).build())).isTrue();
	}

	@Test
	void testCanWriteUserTag_ScimAdminBlockedForMod() {
		var profileManager = mock(ProfileManager.class);
		var adminProfile = new ProfileDto();
		adminProfile.setTag("+user/admin");
		adminProfile.setRole(ADMIN);
		when(profileManager.getUser("admin")).thenReturn(adminProfile);

		var auth = getAuth(getUser("+user/mod"), MOD);
		auth.profileManager = Optional.of(profileManager);

		assertThat(auth.canWriteUserTag("+user/admin")).isFalse();
		var banned = getUser("+user/admin");
		banned.setRole(BANNED);
		assertThat(auth.canWriteUser(banned)).isFalse();
	}

	@Test
	void testCanWriteUserTag_ScimAdminBlockedForRootTagMod() {
		var profileManager = mock(ProfileManager.class);
		var adminProfile = new ProfileDto();
		adminProfile.setTag("+user/admin");
		adminProfile.setRole(ADMIN);
		when(profileManager.getUser("admin")).thenReturn(adminProfile);

		var auth = getAuth(getUser("+user"), MOD);
		auth.profileManager = Optional.of(profileManager);

		assertThat(auth.canWriteUserTag("+user/admin")).isFalse();
	}

	@Test
	void testCanWriteUserTag_ScimAdminAllowedForAdminWithoutScimLookup() {
		var profileManager = mock(ProfileManager.class);
		var auth = getAuth(getUser("+user/root"), ADMIN);
		auth.profileManager = Optional.of(profileManager);

		assertThat(auth.canWriteUserTag("+user/admin")).isTrue();
		verify(profileManager, never()).getUser(anyString());
	}

	@Test
	void testCanWriteUserTag_ScimNonAdminAndMissingProfileAllowedForMod() {
		var profileManager = mock(ProfileManager.class);
		var userProfile = new ProfileDto();
		userProfile.setTag("+user/alice");
		userProfile.setRole(USER);
		when(profileManager.getUser("alice")).thenReturn(userProfile);
		when(profileManager.getUser("localonly")).thenThrow(new NotFoundException("User localonly"));

		var auth = getAuth(getUser("+user/mod"), MOD);
		auth.profileManager = Optional.of(profileManager);

		assertThat(auth.canWriteUserTag("+user/alice")).isTrue();
		assertThat(auth.canWriteUserTag("+user/localonly")).isTrue();
		assertThat(auth.canWriteUserTag("+user")).isTrue();
	}

	@Test
	void testCanWriteUserTag_WithoutScimAllowsNoDbRole() {
		var auth = getAuth(getUser("+user/mod"), MOD);

		assertThat(auth.canWriteUserTag("+user/admin")).isTrue();
	}

	@Test
	void testCanWriteUserTag_BannedLocalRecordOverridesScimAdmin() {
		var profileManager = mock(ProfileManager.class);
		var adminProfile = new ProfileDto();
		adminProfile.setTag("+user/admin");
		adminProfile.setRole(ADMIN);
		when(profileManager.getUser("admin")).thenReturn(adminProfile);

		var bannedAdmin = getUser("+user/admin");
		bannedAdmin.setRole(BANNED);
		when(configCache.getUser("+user/admin")).thenReturn(bannedAdmin);

		var auth = getAuth(getUser("+user/mod"), MOD);
		auth.profileManager = Optional.of(profileManager);

		assertThat(auth.canWriteUserTag("+user/admin")).isTrue();
	}

	@Test
	void testCanWriteUserTag_BannedLocalRecordWithScimUserRequiresMod() {
		var profileManager = mock(ProfileManager.class);
		var userProfile = new ProfileDto();
		userProfile.setTag("+user/bob");
		userProfile.setRole(USER);
		when(profileManager.getUser("bob")).thenReturn(userProfile);

		var bannedBob = getUser("+user/bob");
		bannedBob.setRole(BANNED);
		when(configCache.getUser("+user/bob")).thenReturn(bannedBob);

		var editor = getAuth(getUser("+user/alice", "+user/bob"), EDITOR);
		editor.profileManager = Optional.of(profileManager);
		var mod = getAuth(getUser("+user/mod"), MOD);
		mod.profileManager = Optional.of(profileManager);

		assertThat(editor.canWriteUserTag("+user/bob")).isFalse();
		assertThat(mod.canWriteUserTag("+user/bob")).isTrue();
	}

	@Test
	void testCanWriteUserTag_SubOriginPreservesOriginInScimLookup() {
		var profileManager = mock(ProfileManager.class);
		var adminProfile = new ProfileDto();
		adminProfile.setTag("+user/admin@sub");
		adminProfile.setRole(ADMIN);
		when(profileManager.getUser("admin@sub")).thenReturn(adminProfile);

		var auth = getAuth("@sub", getUser("+user/mod@sub"), MOD);
		auth.profileManager = Optional.of(profileManager);

		assertThat(auth.canWriteUserTag("+user/admin@sub")).isFalse();
		verify(profileManager).getUser("admin@sub");
	}

	@Test
	void testCanWriteUserTag_DeletorTombstoneChecksTargetAdmin() {
		var profileManager = mock(ProfileManager.class);
		var adminProfile = new ProfileDto();
		adminProfile.setTag("+user/admin");
		adminProfile.setRole(ADMIN);
		when(profileManager.getUser("admin")).thenReturn(adminProfile);

		var auth = getAuth(getUser("+user/mod"), MOD);
		auth.profileManager = Optional.of(profileManager);

		assertThat(auth.canWriteUserTag("+user/admin/deleted")).isFalse();
	}

	@Test
	void testUserPageable() {
		var pageable = PageRequest.of(0, 20, Sort.by("external->ids[0]", "external", "tag"));

		assertThat(getAuth(getUser("+user/test"), USER).userPageable(pageable).getSort().toList())
			.extracting(Sort.Order::getProperty)
			.containsExactly("tag");
		assertThat(getAuth(getUser("+user/test"), MOD).userPageable(pageable).getSort().toList())
			.extracting(Sort.Order::getProperty)
			.containsExactly("external->ids[0]", "external", "tag");
	}

	@Test
	void testFilterSort_PrivatePluginWithAccess() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("_custom");
		var auth = getAuth(user, VIEWER);

		var pageable = PageRequest.of(0, 20, Sort.by("plugins->_custom->field"));
		assertThat(auth.pageable(pageable).getSort().isSorted())
			.isTrue();
	}

	@Test
	void testFilterSort_PrivatePluginWithoutAccess() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		var pageable = PageRequest.of(0, 20, Sort.by("plugins->_custom->field"));
		assertThat(auth.pageable(pageable).getSort().isUnsorted())
			.isTrue();
	}

	@Test
	void testFilterSort_PublicPlugin() {
		var user = getUser("+user/test");
		var auth = getAuth(user, VIEWER);

		var pageable = PageRequest.of(0, 20, Sort.by("plugins->plugin/custom->field"));
		assertThat(auth.pageable(pageable).getSort().isSorted())
			.isTrue();
	}

	@Test
	void testFilterSort_MetadataPrivatePluginWithAccess() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("_custom");
		var auth = getAuth(user, VIEWER);

		var pageable = PageRequest.of(0, 20, Sort.by("metadata->plugins->_custom->field"));
		assertThat(auth.pageable(pageable).getSort().isSorted())
			.isTrue();
	}

	@Test
	void testFilterSort_MetadataPrivatePluginWithoutAccess() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		var pageable = PageRequest.of(0, 20, Sort.by("metadata->plugins->_custom->field"));
		assertThat(auth.pageable(pageable).getSort().isUnsorted())
			.isTrue();
	}

	@Test
	void testFilterSort_MetadataRemotePrivatePluginWithAccess() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("_plugin/secret");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.pageable(PageRequest.of(0, 20, Sort.by("metadata->remotePlugins->_plugin/secret"))).getSort().isSorted())
			.isTrue();
		assertThat(auth.pageable(PageRequest.of(0, 20, Sort.by("metadata->remotePlugins->_plugin/secret:num"))).getSort().isSorted())
			.isTrue();
	}

	@Test
	void testFilterSort_MetadataRemotePrivatePluginWithoutAccess() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		assertThat(auth.pageable(PageRequest.of(0, 20, Sort.by("metadata->remotePlugins->_plugin/secret"))).getSort().isUnsorted())
			.isTrue();
		assertThat(auth.pageable(PageRequest.of(0, 20, Sort.by("metadata->remotePlugins->_plugin/secret:num"))).getSort().isUnsorted())
			.isTrue();
		assertThat(auth.pageable(PageRequest.of(0, 20, Sort.by("metadata->remotePlugins->plugin/comment:num"))).getSort().isSorted())
			.isTrue();
	}

	@Test
	void testFilterSort_PrivateTagValueWithAccess() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("_custom");
		var auth = getAuth(user, VIEWER);

		var pageable = PageRequest.of(0, 20, Sort.by("tags->_custom/progress:num"));
		assertThat(auth.pageable(pageable).getSort().isSorted())
			.isTrue();
	}

	@Test
	void testFilterSort_PrivateTagValueWithoutAccess() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		var pageable = PageRequest.of(0, 20, Sort.by("tags->_custom/progress:num"));
		assertThat(auth.pageable(pageable).getSort().isUnsorted())
			.isTrue();
	}

	@Test
	void testFilterSort_PublicTagValue() {
		var user = getUser("+user/test");
		var auth = getAuth(user, VIEWER);

		var pageable = PageRequest.of(0, 20, Sort.by("tags->plugin/duration"));
		assertThat(auth.pageable(pageable).getSort().isSorted())
			.isTrue();
	}

	@Test
	void testFilterSort_MixedSortsKeepsAuthorized() {
		var user = getUser("+user/test");
		var auth = getAuth(user, USER);

		var pageable = PageRequest.of(0, 20, Sort.by("modified", "plugins->_custom->field"));
		var filtered = auth.pageable(pageable);
		assertThat(filtered.getSort().isSorted())
			.isTrue();
		assertThat(filtered.getSort().stream().count())
			.isEqualTo(1);
		assertThat(filtered.getSort().getOrderFor("modified"))
			.isNotNull();
	}

	@Test
	void testGetHiddenTags_Public() {
		var user = getUser("+user/test");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.hiddenTags(List.of("custom")))
			.isEmpty();
	}

	@Test
	void testGetHiddenTags_Protected() {
		var user = getUser("+user/test");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.hiddenTags(List.of("+custom")))
			.isEmpty();
	}

	@Test
	void testGetHiddenTags_PrivateTagReadAccess() {
		var user = getUser("+user/test");
		user.getTagReadAccess().add("_custom");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.hiddenTags(List.of("_custom")))
			.isEmpty();
	}

	@Test
	void testGetHiddenTags_PrivateReadAccess() {
		var user = getUser("+user/test");
		user.getReadAccess().add("_custom");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.hiddenTags(List.of("_custom")))
			.isEmpty();
	}

	@Test
	void testGetHiddenTags_PrivateWriteAccessHidden() {
		var user = getUser("+user/test");
		user.getWriteAccess().add("_custom");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.hiddenTags(List.of("_custom")))
			.contains("_custom");
	}

	@Test
	void testGetHiddenTags_PrivateHidden() {
		var user = getUser("+user/test");
		var auth = getAuth(user, VIEWER);

		assertThat(auth.hiddenTags(List.of("_custom")))
			.contains("_custom");
	}

	@Test
	void testCanWriteUser_AddPublicReadAccess() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+user/alice");
		user.getWriteAccess().add("custom");
		var auth = getAuth(user, USER);
		var alice = getUser("+user/alice");
		auth.configs = getConfigCache(alice);

		var aliceMod = getUser("+user/alice");
		aliceMod.getReadAccess().add("custom");
		assertThat(auth.canWriteUser(aliceMod))
			.isTrue();
	}

	@Test
	void testCanWriteUser_AddPublicReadAccessFailed() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+user/alice");
		var auth = getAuth(user, USER);
		var alice = getUser("+user/alice");
		auth.configs = getConfigCache(alice);

		var aliceMod = getUser("+user/alice");
		aliceMod.getReadAccess().add("custom");
		assertThat(auth.canWriteUser(aliceMod))
			.isFalse();
	}

	@Test
	void testCanWriteUser_AddPublicReadAccessFailedUser() {
		var user = getUser("+user/test");
		user.getWriteAccess().add("custom");
		var auth = getAuth(user, USER);
		var alice = getUser("+user/alice");
		auth.configs = getConfigCache(alice);

		var aliceMod = getUser("+user/alice");
		aliceMod.getReadAccess().add("custom");
		assertThat(auth.canWriteUser(aliceMod))
			.isFalse();
	}

	@Test
	void testCanWriteUser_AddPublicWriteAccessFailed() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+user/alice");
		user.getWriteAccess().add("custom");
		var auth = getAuth(user, USER);
		var alice = getUser("+user/alice");
		auth.configs = getConfigCache(alice);

		var aliceMod = getUser("+user/alice");
		aliceMod.getWriteAccess().add("custom");
		assertThat(auth.canWriteUser(aliceMod))
			.isFalse();
	}

	@Test
	void testCanWriteUser_AddProtectedReadAccess() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+user/alice");
		user.getWriteAccess().add("+custom");
		var auth = getAuth(user, USER);
		var alice = getUser("+user/alice");
		auth.configs = getConfigCache(alice);

		var aliceMod = getUser("+user/alice");
		aliceMod.getReadAccess().add("+custom");
		assertThat(auth.canWriteUser(aliceMod))
			.isTrue();
	}

	@Test
	void testCanWriteUser_AddProtectedReadAccessFailed() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+user/alice");
		var auth = getAuth(user, USER);
		var alice = getUser("+user/alice");
		auth.configs = getConfigCache(alice);

		var aliceMod = getUser("+user/alice");
		aliceMod.getReadAccess().add("+custom");
		assertThat(auth.canWriteUser(aliceMod))
			.isFalse();
	}

	@Test
	void testCanWriteUser_AddProtectedReadAccessFailedUser() {
		var user = getUser("+user/test");
		user.getWriteAccess().add("+custom");
		var auth = getAuth(user, USER);
		var alice = getUser("+user/alice");
		auth.configs = getConfigCache(alice);

		var aliceMod = getUser("+user/alice");
		aliceMod.getReadAccess().add("+custom");
		assertThat(auth.canWriteUser(aliceMod))
			.isFalse();
	}

	@Test
	void testCanWriteUser_AddProtectedWriteAccess() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+user/alice");
		user.getWriteAccess().add("+custom");
		var auth = getAuth(user, USER);
		var alice = getUser("+user/alice");
		auth.configs = getConfigCache(alice);

		var aliceMod = getUser("+user/alice");
		aliceMod.getWriteAccess().add("+custom");
		assertThat(auth.canWriteUser(aliceMod))
			.isTrue();
	}

	@Test
	void testCanWriteUser_AddProtectedWriteAccessFailed() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+user/alice");
		var auth = getAuth(user, USER);
		var alice = getUser("+user/alice");
		auth.configs = getConfigCache(alice);

		var aliceMod = getUser("+user/alice");
		aliceMod.getWriteAccess().add("+custom");
		assertThat(auth.canWriteUser(aliceMod))
			.isFalse();
	}

	@Test
	void testCanWriteUser_AddPrivateReadAccess() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+user/alice");
		user.getWriteAccess().add("_custom");
		var auth = getAuth(user, USER);
		var alice = getUser("+user/alice");
		auth.configs = getConfigCache(alice);

		var aliceMod = getUser("+user/alice");
		aliceMod.getReadAccess().add("_custom");
		assertThat(auth.canWriteUser(aliceMod))
			.isTrue();
	}

	@Test
	void testCanWriteUser_AddPrivateReadAccessFailed() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+user/alice");
		var auth = getAuth(user, USER);
		var alice = getUser("+user/alice");
		auth.configs = getConfigCache(alice);

		var aliceMod = getUser("+user/alice");
		aliceMod.getReadAccess().add("_custom");
		assertThat(auth.canWriteUser(aliceMod))
			.isFalse();
	}

	@Test
	void testCanWriteUser_AddPrivateReadAccessFailedUser() {
		var user = getUser("+user/test");
		user.getWriteAccess().add("_custom");
		var auth = getAuth(user, USER);
		var alice = getUser("+user/alice");
		auth.configs = getConfigCache(alice);

		var aliceMod = getUser("+user/alice");
		aliceMod.getReadAccess().add("_custom");
		assertThat(auth.canWriteUser(aliceMod))
			.isFalse();
	}

	@Test
	void testCanWriteUser_AddPrivateWriteAccess() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+user/alice");
		user.getWriteAccess().add("_custom");
		var auth = getAuth(user, USER);
		var alice = getUser("+user/alice");
		auth.configs = getConfigCache(alice);

		var aliceMod = getUser("+user/alice");
		aliceMod.getWriteAccess().add("_custom");
		assertThat(auth.canWriteUser(aliceMod))
			.isTrue();
	}

	@Test
	void testCanWriteUser_AddPrivateWriteAccessFailed() {
		var user = getUser("+user/test");
		user.getTagWriteAccess().add("+user/alice");
		var auth = getAuth(user, USER);
		var alice = getUser("+user/alice");
		auth.configs = getConfigCache(alice);

		var aliceMod = getUser("+user/alice");
		aliceMod.getWriteAccess().add("_custom");
		assertThat(auth.canWriteUser(aliceMod))
			.isFalse();
	}

	@Test
	void testCanSubscribeToRef_Readable() {
		var auth = getAuth(getUser("+user/test"), VIEWER);
		var ref = getRef("public");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canSubscribeTo("/topic/ref/default/https%3A%2F%2Fjasperkm.info%2F"))
			.isTrue();
	}

	@Test
	void testCanSubscribeToRef_NotReadableFailed() {
		var auth = getAuth(getUser("+user/test"), VIEWER);
		var ref = getRef("_secret");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canSubscribeTo("/topic/ref/default/https%3A%2F%2Fjasperkm.info%2F"))
			.isFalse();
	}

	@Test
	void testCanSubscribeToRef_Missing() {
		var auth = getAuth(getUser("+user/test"), VIEWER);

		assertThat(auth.canSubscribeTo("/topic/ref/default/https%3A%2F%2Fjasperkm.info%2F"))
			.isTrue();
	}

	@Test
	void testCanSubscribeToRef_MissingSubOrigin() {
		var auth = getAuth(getUser("+user/test"), VIEWER);

		assertThat(auth.canSubscribeTo("/topic/ref/@sub/https%3A%2F%2Fjasperkm.info%2F"))
			.isTrue();
	}

	@Test
	void testCanSubscribeToRef_MissingSubOriginNotReadableFailed() {
		var auth = getAuth(getUser("+user/test"), VIEWER);
		var ref = getRef("_secret");
		ref.setOrigin("@sub");
		auth.refRepository = getRefRepo(ref);

		assertThat(auth.canSubscribeTo("/topic/ref/@sub/https%3A%2F%2Fjasperkm.info%2F"))
			.isFalse();
	}

	@Test
	void testCanSubscribeToRef_MissingOtherOriginFailed() {
		var auth = getAuth("@other", getUser("+user/test"), VIEWER);

		assertThat(auth.canSubscribeTo("/topic/ref/default/https%3A%2F%2Fjasperkm.info%2F"))
			.isFalse();
	}

	@Test
	void testCanSubscribeToRef_MissingPrivateTagUrlFailed() {
		var auth = getAuth(getUser("+user/test"), VIEWER);

		assertThat(auth.canSubscribeTo("/topic/ref/default/tag%3A%2F_secret"))
			.isFalse();
	}

	@Test
	void testCapturesAllRequiresEveryTarget() {
		var required = qtList("", List.of("+news", "+admin"));

		assertThat(Auth.capturesAll(qtList("", List.of("+news")), required)).isFalse();
		assertThat(Auth.capturesAll(qtList("", List.of("+news", "+admin", "+other")), required)).isTrue();
	}
}
