package jasper.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.fge.jsonpatch.JsonPatch;
import jasper.IntegrationTest;
import jasper.SqlCapture;
import jasper.component.ConfigCache;
import jasper.component.Ingest;
import jasper.domain.Metadata;
import jasper.domain.Plugin;
import jasper.domain.Ref;
import jasper.domain.Template;
import jasper.domain.User;
import jasper.errors.AlreadyExistsException;
import jasper.errors.InvalidPatchException;
import jasper.errors.InvalidQueryException;
import jasper.errors.ModifiedException;
import jasper.repository.PluginRepository;
import jasper.repository.RefRepository;
import jasper.repository.TemplateRepository;
import jasper.repository.UserRepository;
import jasper.repository.filter.RefFilter;
import jasper.repository.spec.RefSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@WithMockUser("+user/tester")
@IntegrationTest
public class RefServiceIT {

	@Autowired
	RefService refService;

	@Autowired
	RefRepository refRepository;

	@Autowired
	Ingest ingest;

	@Autowired
	PluginRepository pluginRepository;

	@Autowired
	UserRepository userRepository;

	@Autowired
	ConfigCache configCache;

	@Autowired
	TemplateRepository templateRepository;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	TransactionTemplate transactionTemplate;

	static final String URL = "https://www.example.com/";

	Plugin getPlugin(String tag) {
		var plugin = new Plugin();
		plugin.setTag(tag);
		var mapper = new ObjectMapper();
		try {
			plugin.setSchema((ObjectNode) mapper.readTree("""
			{
				"properties": {
					"name": { "type": "string" },
					"age": { "type": "uint32" }
				}
			}"""));
			plugin.setDefaults((ObjectNode) mapper.readTree("""
			{
				"name": "bob",
				"age": 42
			}"""));
		} catch (JsonProcessingException e) {
			throw new RuntimeException(e);
		}
		return plugin;
	}

	@BeforeEach
	void init() {
		refRepository.deleteAll();
		pluginRepository.deleteAll();
		userRepository.deleteAll();
		configCache.clearUserCache();
		configCache.clearPluginCache();
		configCache.clearTemplateCache();
	}

	@Test
	void testCreateUntaggedRef() {
		var ref = new Ref();
		ref.setUrl(URL);

		refService.create(ref);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
	}

	@Test
	void testCreateUntaggedRemoteRefFailed() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setOrigin("@remote");

		assertThatThrownBy(() -> refService.create(ref))
			.isInstanceOf(AccessDeniedException.class);
	}

	@Test
	void testCreateDuplicateRefFails() {
		var existing = new Ref();
		existing.setUrl(URL);
		existing.setTags(new ArrayList<>(List.of("+user/tester")));
		refRepository.save(existing);
		var ref = new Ref();
		ref.setUrl(URL);

		assertThatThrownBy(() -> refService.create(ref))
			.isInstanceOf(AlreadyExistsException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
	}

	@Test
	void testCreateDuplicateAltRefPasses() {
		var existing = new Ref();
		existing.setUrl("https://www.different.com/");
		existing.setTags(new ArrayList<>(List.of("+user/tester")));
		existing.setAlternateUrls(List.of(URL));
		refRepository.save(existing);
		var ref = new Ref();
		ref.setUrl(URL);

		refService.create(ref);

		assertThat(refRepository.existsByUrlAndOrigin("https://www.different.com/", ""))
			.isTrue();
		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
	}

	@Test
	void testCreateRefWithPublicTag() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("public")));

		refService.create(ref);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
	}

	@Test
	void testCreateRefWithPublicTagRemoteFails() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setOrigin("@remote");
		ref.setTags(new ArrayList<>(List.of("public")));

		assertThatThrownBy(() -> refService.create(ref))
			.isInstanceOf(AccessDeniedException.class);
	}

	@Test
	void testCreateRefWithReadableTags() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("public", "custom", "tags")));

		refService.create(ref);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
	}

	@Test
	void testCreateRefWithUnreadableTagsFails() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("_secret")));

		assertThatThrownBy(() -> refService.create(ref))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isFalse();
	}

	@Test
	void testCreateRefWithPrivateTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("_secret"));
		userRepository.save(user);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("_secret")));

		refService.create(ref);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getTags())
			.containsExactly("_secret", "_seal/user/tester");
	}

	@Test
	void testCreateRefWithUserTags() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("+user/tester")));

		refService.create(ref);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getTags())
			.containsExactly("+user/tester", "_seal/user/tester");
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getExpandedTags())
			.containsExactly("+user/tester", "_seal/user/tester", "_seal/user", "_seal", "+user");
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "ADMIN")
	void testAdminCreateRefKeepsAuditSeal() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("public", "_seal/user/other")));

		refService.create(ref);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getTags())
			.containsExactly("public", "_seal/user/other", "_seal/user/tester");
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "MOD")
	void testCreateRefReplacesAuditSeal() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("public", "_seal/user/other", "_seal/system", "seal")));

		refService.create(ref);

		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getTags())
			.containsExactly("public", "_seal/user/tester");
	}

	@Test
	@WithMockUser("_user/tester")
	void testCreateRefWithPrivateUserTags() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("_user/tester")));

		refService.create(ref);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getTags())
			.containsExactly("_user/tester", "_seal/user/tester");
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").get().getExpandedTags())
			.containsExactly("_user/tester", "_seal/user/tester", "_seal/user", "_seal", "_user");
	}

	@Test
	@WithMockUser("_user/tester")
	void testCreateRefWithPrivateUserTagsFailed() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("_user/other")));

		assertThatThrownBy(() -> refService.create(ref))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isFalse();
	}

	@Test
	void testGetUntaggedRef() {
		var ref = new Ref();
		ref.setUrl(URL);
		refRepository.save(ref);

		assertThatThrownBy(() -> refService.get(ref.getUrl(), ref.getOrigin()))
			.isInstanceOf(AccessDeniedException.class);
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = {"MOD"})
	void testGetUntaggedRefMod() {
		var ref = new Ref();
		ref.setUrl(URL);
		refRepository.save(ref);

		var fetch = refService.get(ref.getUrl(), ref.getOrigin());

		assertThat(fetch)
			.isNotNull();
	}

	@Test
	void testGetUntaggedRemoteRef() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setOrigin("@remote");
		refRepository.save(ref);

		assertThatThrownBy(() -> refService.get(ref.getUrl(), ref.getOrigin()))
			.isInstanceOf(AccessDeniedException.class);
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = {"MOD"})
	void testGetUntaggedRemoteRefMod() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setOrigin("@remote");
		refRepository.save(ref);

		var fetch = refService.get(ref.getUrl(), ref.getOrigin());

		assertThat(fetch)
			.isNotNull();
	}

	@Test
	void testGetPageUntaggedRef() {
		var ref = new Ref();
		ref.setUrl(URL);
		refRepository.save(ref);

		var page = refService.page(
			RefFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = {"MOD"})
	void testGetPageUntaggedRef_Mod() {
		var ref = new Ref();
		ref.setUrl(URL);
		refRepository.save(ref);

		var page = refService.page(
			RefFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	@Test
	void testGetPageUntaggedRemoteRef() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setOrigin("@remote");
		refRepository.save(ref);

		var page = refService.page(
			RefFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = {"MOD"})
	void testGetPageUntaggedRemoteRef_Mod() {
		var ref = new Ref();
		ref.setOrigin("@remote");
		ref.setUrl(URL);
		refRepository.save(ref);

		var page = refService.page(
			RefFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = {"ADMIN"})
	void testGetPageUntaggedRemoteRef_Admin() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setOrigin("@remote");
		refRepository.save(ref);

		var page = refService.page(
			RefFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	Ref refWithTags(String... tags) {
		var ref = new Ref();
		ref.setUrl(URL + UUID.randomUUID());
		ref.setTags(new ArrayList<>(List.of(tags)));
		refRepository.save(ref);
		return ref;
	}

	@Test
	void testGetPageRef() {
		refWithTags("public");

		var page = refService.page(
			RefFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	@Test
	void testGetPageRefWithQuery() {
		refWithTags("public");
		refWithTags("public", "custom", "extra");

		var page = refService.page(
			RefFilter
				.builder()
				.query("custom")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	@Test
	void testGetEmptyPageRefWithEmptyQuery() {
		refWithTags("public");
		refWithTags("public", "custom", "extra");

		var page = refService.page(
			RefFilter
				.builder()
				.query("!@*")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testGetEmptyPageRefWithEmptyQueryNoTags() {
		refWithTags();
		refWithTags("public");
		refWithTags("public", "custom", "extra");

		var page = refService.page(
			RefFilter
				.builder()
				.query("!@*")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testGetPageWithNotQueryRef() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(List.of("public", "test"));
		refRepository.save(ref);

		var page = refService.page(
			RefFilter
				.builder()
				.query("!test")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}


	@Test
	void testGetPageWithNotQueryFoundRef() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(List.of("public"));
		refRepository.save(ref);

		var page = refService.page(
			RefFilter
				.builder()
				.query("!test")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	@Test
	void testGetPageRefWithQueryPrivateTagFailed() {
		refWithTags("public");
		refWithTags("public", "_custom", "extra");

		assertThatThrownBy(() -> refService.page(
			RefFilter
				.builder()
				.query("_custom")
				.build(),
			PageRequest.of(0, 10)))
			.isInstanceOf(AccessDeniedException.class);
	}

	@Test
	void testGetPageRefWithNotQuery() {
		refWithTags("public", "custom");
		refWithTags("public", "custom", "extra");

		var page = refService.page(
			RefFilter
				.builder()
				.query("!custom | extra")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	Ref refWithOriginTags(String origin, String... tags) {
		var ref = new Ref();
		ref.setOrigin(origin);
		ref.setUrl(URL + UUID.randomUUID());
		ref.setTags(new ArrayList<>(List.of(tags)));
		refRepository.save(ref);
		return ref;
	}

	@Test
	void testGetPageRemoteRefWithQuery() {
		refWithOriginTags("@remote", "public");
		refWithOriginTags("@remote", "public", "custom", "extra");

		var page = refService.page(
			RefFilter
				.builder()
				.query("custom@*")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}


	@Test
	void testGetPageRefWithOriginQuery() {
		refWithOriginTags("@a", "public", "custom");
		refWithOriginTags("@b", "public", "custom", "extra");

		var page = refService.page(
			RefFilter
				.builder()
				.query("custom@a")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	@Test
	void testGetEmptyPageRefWithOriginEmptyQuery() {
		refWithOriginTags("@a", "public");
		refWithOriginTags("@a", "public", "custom", "extra");

		var page = refService.page(
			RefFilter
				.builder()
				.query("!@*")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testGetEmptyPageRefWithOriginEmptyQueryNoTags() {
		refWithOriginTags("@a");
		refWithOriginTags("@b");
		refWithOriginTags("@a", "public");
		refWithOriginTags("@a", "public", "custom", "extra");

		var page = refService.page(
			RefFilter
				.builder()
				.query("!@*")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testGetPageRefWithOriginOrQuery() {
		refWithOriginTags("@a", "public", "custom");
		refWithOriginTags("@b", "public", "custom", "extra");
		refWithOriginTags("@c", "public", "custom", "extra");

		var page = refService.page(
			RefFilter
				.builder()
				.query("custom@a | custom@b")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(2);
	}

	@Test
	void testGetPageRefWithOriginOrExtraSpacesQuery() {
		refWithOriginTags("@a", "public", "custom");
		refWithOriginTags("@b", "public", "custom", "extra");
		refWithOriginTags("@c", "public", "custom", "extra");

		var page = refService.page(
			RefFilter
				.builder()
				.query("  custom@a  |  custom@b  : extra@b  ")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(2);
	}

	@Test
	void testGetPageRefWithNotOriginQuery() {
		refWithOriginTags("@a", "public", "custom");
		refWithOriginTags("@b", "public", "custom", "extra");
		refWithOriginTags("@c", "public", "custom", "extra");

		var page = refService.page(
			RefFilter
				.builder()
				.query("!custom@c:extra@*")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	@Test
	void testGetPageRefWithImpossibleOriginQuery() {
		refWithOriginTags("@a", "public", "custom");
		refWithOriginTags("@b", "public", "custom", "extra");
		refWithOriginTags("@c", "public", "custom", "extra");

		var page = refService.page(
			RefFilter
				.builder()
				.query("custom@a:custom@b")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testGetPageRefWithPublicTag() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(List.of("public"));
		refRepository.save(ref);

		var page = refService.page(
			RefFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	@Test
	void testGetPageRefWithReadableTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("custom"));
		userRepository.save(user);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(List.of("custom"));
		refRepository.save(ref);

		var page = refService.page(
			RefFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
	}

	@Test
	void testGetPageRefWithReadablePrivateTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("_secret", "_hot", "sauce"));
		userRepository.save(user);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(List.of("_secret", "_other"));
		refRepository.save(ref);

		var page = refService.page(
			RefFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
		assertThat(page.getContent().get(0).getTags())
			.containsExactly("_secret");
	}

	@Test
	void testGetPageRefWithUnreadablePrivateTags() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(List.of("_secret"));
		refRepository.save(ref);

		var page = refService.page(
			RefFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(0);
	}

	@Test
	void testGetPageRefFiltersUnreadablePrivateTags() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(List.of("public", "_secret"));
		refRepository.save(ref);

		var page = refService.page(
			RefFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
		assertThat(page.getContent().get(0).getTags())
			.containsExactly("public");
	}

	@Test
	void testGetPageRefWithPlugin() {
		pluginRepository.save(getPlugin("plugin/test"));
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("public", "plugin/test")));
		ingest.create("", ref);

		var page = refService.page(
			RefFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
		assertThat(page.getContent().get(0).getTags())
			.containsExactly("public", "plugin/test");
		assertThat(page.getContent().get(0).getPlugins().has("plugin/test"))
			.isTrue();
	}

	@Test
	void testGetPageRefWithUnreadablePlugin() {
		pluginRepository.save(getPlugin("_plugin/test"));
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("public", "_plugin/test")));
		ingest.create("", ref);

		var page = refService.page(
			RefFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
		assertThat(page.getContent().get(0).getTags())
			.containsExactly("public");
		assertThat(page.getContent().get(0).getPlugins())
			.isNull();
	}

	@Test
	void testGetPageRefWithFilteredPlugin() {
		pluginRepository.save(getPlugin("plugin/test"));
		pluginRepository.save(getPlugin("_plugin/test"));
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("public", "plugin/test", "_plugin/test")));
		ingest.create("", ref);

		var page = refService.page(
			RefFilter.builder().build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
		assertThat(page.getContent().get(0).getTags())
			.containsExactly("public", "plugin/test");
		assertThat(page.getContent().get(0).getPlugins().has("plugin/test"))
			.isTrue();
	}

	@Test
	void testGetPageRefResponses() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(List.of("public"));
		refRepository.save(ref);
		var response = new Ref();
		var responseURL = URL + UUID.randomUUID();
		response.setUrl(responseURL);
		response.setSources(List.of(URL));
		response.setTags(List.of("public"));
		refRepository.save(response);

		var page = refService.page(
			RefFilter.builder()
				.responses(URL)
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
		assertThat(page.getContent().getFirst().getUrl())
			.isEqualTo(responseURL);
	}

	@Test
	void testGetPageRefSources() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(List.of("public"));
		refRepository.save(ref);
		var response = new Ref();
		var responseURL = URL + UUID.randomUUID();
		response.setUrl(responseURL);
		response.setSources(List.of(URL));
		response.setTags(List.of("public"));
		refService.create(response);

		var page = refService.page(
			RefFilter.builder()
				.sources(responseURL)
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
		assertThat(page.getContent().getFirst().getUrl())
			.isEqualTo(URL);
	}

	@Test
	void testGetPageRefScheme() {
		var ref1 = new Ref();
		ref1.setUrl(URL);
		ref1.setTags(List.of("public"));
		refRepository.save(ref1);
		var ref2 = new Ref();
		ref2.setUrl("other:test");
		ref2.setTags(List.of("public"));
		refRepository.save(ref2);

		var page = refService.page(
			RefFilter.builder()
				.scheme("other:")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
		assertThat(page.getContent().getFirst().getUrl())
			.isEqualTo("other:test");
	}

	@Test
	void testGetPageRefSearch() {
		var ref1 = new Ref();
		ref1.setUrl(URL);
		ref1.setTitle("Yes");
		ref1.setTags(List.of("public"));
		refRepository.save(ref1);
		var ref2 = new Ref();
		ref1.setTitle("No");
		ref2.setUrl(URL + "2");
		ref2.setTags(List.of("public"));
		refRepository.save(ref2);

		var page = refService.page(
			RefFilter.builder()
				.search("yes")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
		assertThat(page.getContent().getFirst().getUrl())
			.isEqualTo(URL);
	}

	@Test
	void testGetPageRefSearchFuzzySubstring() {
		var ref1 = new Ref();
		ref1.setUrl(URL + "/pg-guide");
		ref1.setTitle("PostgreSQL Trigram Guide");
		ref1.setTags(List.of("public"));
		refRepository.save(ref1);
		var ref2 = new Ref();
		ref2.setUrl(URL + "/other");
		ref2.setTitle("Unrelated Article");
		ref2.setComment("Notes on pg_trgm indexing");
		ref2.setTags(List.of("public"));
		refRepository.save(ref2);

		var page = refService.page(
			RefFilter.builder()
				.search("postgr")
				.rankedOrder(true)
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements()).isEqualTo(1);
		assertThat(page.getContent().getFirst().getUrl()).isEqualTo(URL + "/pg-guide");

		var urlPage = refService.page(
			RefFilter.builder()
				.search("pg-gui")
				.rankedOrder(true)
				.build(),
			PageRequest.of(0, 10));

		assertThat(urlPage.getTotalElements()).isEqualTo(1);
		assertThat(urlPage.getContent().getFirst().getUrl()).isEqualTo(URL + "/pg-guide");

		// Comments use full-text search only, not fuzzy/substring matching
		assertThat(refService.count(RefFilter.builder().search("indexi").build())).isZero();

		var commentFulltextPage = refService.page(
			RefFilter.builder()
				.search("indexing")
				.rankedOrder(true)
				.build(),
			PageRequest.of(0, 10));

		assertThat(commentFulltextPage.getTotalElements()).isEqualTo(1);
		assertThat(commentFulltextPage.getContent().getFirst().getUrl()).isEqualTo(URL + "/other");
	}

	@Test
	@jasper.DisabledOnSqlite
	void testGetPageRefSearchFuzzyTypoPostgres() {
		var ref1 = new Ref();
		ref1.setUrl(URL + "/pg-guide");
		ref1.setTitle("PostgreSQL Trigram Guide");
		ref1.setTags(List.of("public"));
		refRepository.save(ref1);
		var ref2 = new Ref();
		ref2.setUrl(URL + "/other");
		ref2.setTitle("Unrelated Article");
		ref2.setTags(List.of("public"));
		refRepository.save(ref2);

		var page = refService.page(
			RefFilter.builder()
				.search("postgreql")
				.rankedOrder(true)
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements()).isEqualTo(1);
		assertThat(page.getContent().getFirst().getUrl()).isEqualTo(URL + "/pg-guide");
	}

	@Test
	void testGetPageRefSearchFuzzyDisabled() throws Exception {
		var ref = new Ref();
		ref.setUrl(URL + "/pg-guide");
		ref.setTitle("PostgreSQL Trigram Guide");
		ref.setTags(List.of("public"));
		refRepository.save(ref);
		var existing = templateRepository.findByTemplateAndOrigin("_config/server", "");
		var server = existing.orElseGet(() -> {
			var t = new Template();
			t.setTag("_config/server");
			t.setOrigin("");
			return t;
		});
		var original = server.getConfig();
		server.setConfig((ObjectNode) new ObjectMapper().readTree("{\"fuzzySearch\": false}"));
		templateRepository.save(server);
		configCache.clearTemplateCache();
		try {
			var page = refService.page(
				RefFilter.builder()
					.search("postgr")
					.rankedOrder(true)
					.build(),
				PageRequest.of(0, 10));

			assertThat(page.getTotalElements()).isZero();
			assertThat(refService.count(RefFilter.builder().search("postgr").build())).isZero();
			assertThat(refService.count(RefFilter.builder().search("trigram").build())).isEqualTo(1);
		} finally {
			if (existing.isPresent()) {
				server.setConfig(original);
				templateRepository.save(server);
			} else {
				templateRepository.delete(server);
			}
			configCache.clearTemplateCache();
		}
	}

	@Test
	void testGetPageRefSearchFuzzyWordSimilarity() {
		var ref1 = new Ref();
		ref1.setUrl(URL + "/one");
		ref1.setTitle("PostgreSQL");
		ref1.setTags(List.of("public"));
		refRepository.save(ref1);
		var ref2 = new Ref();
		ref2.setUrl(URL + "/two");
		ref2.setTitle("Unrelated");
		ref2.setTags(List.of("public"));
		refRepository.save(ref2);

		assertThat(refService.count(RefFilter.builder().search("postgr").build())).isEqualTo(1);
		assertThat(refService.count(RefFilter.builder().search("gresql").build())).isEqualTo(1);
		assertThat(refService.count(RefFilter.builder().search("e_q").build())).isZero();
	}

	@Test
	void testGetPageRefSearchFuzzyCandidateGate() {
		var isPostgres = Boolean.TRUE.equals(jdbc.execute((java.sql.Connection c) ->
			c.getMetaData().getDatabaseProductName().toLowerCase().contains("postgresql")));
		var base = Instant.now().minus(1, ChronoUnit.DAYS);
		transactionTemplate.executeWithoutResult(status -> {
			if (isPostgres) {
				jdbc.update("""
					INSERT INTO ref (url, origin, title, comment, tags, metadata, published, created, modified)
					SELECT 'https://www.example.com/bulk/' || i, '', 'Bulk Item ' || i, '', '["public","broad"]'::jsonb,
						'{"expandedTags":["public","broad"]}'::jsonb,
						?::timestamp + (i || ' milliseconds')::interval,
						?::timestamp + (i || ' milliseconds')::interval,
						?::timestamp + (i || ' milliseconds')::interval
					FROM generate_series(1, ?) AS s(i)""",
					java.sql.Timestamp.from(base), java.sql.Timestamp.from(base), java.sql.Timestamp.from(base),
					RefService.FUZZY_CANDIDATE_LIMIT);
			} else {
				var rows = new ArrayList<Object[]>(RefService.FUZZY_CANDIDATE_LIMIT);
				for (int i = 1; i <= RefService.FUZZY_CANDIDATE_LIMIT; i++) {
					var ts = base.plusMillis(i).toString();
					rows.add(new Object[]{
						"https://www.example.com/bulk/" + i, "", "Bulk Item " + i, "",
						"[\"public\",\"broad\"]", "{\"expandedTags\":[\"public\",\"broad\"]}", ts, ts, ts
					});
				}
				jdbc.batchUpdate("""
					INSERT INTO ref (url, origin, title, comment, tags, metadata, published, created, modified)
					VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""", rows);
			}
		});

		var exact = new Ref();
		exact.setUrl(URL + "/pg-guide");
		exact.setTitle("PostgreSQL Trigram Guide");
		exact.setTags(List.of("public", "broad", "narrow"));
		exact.setMetadata(Metadata.builder().expandedTags(List.of("public", "broad", "narrow")).build());
		refRepository.save(exact);

		var fuzzyOnly = new Ref();
		fuzzyOnly.setUrl(URL + "/fuzzy-only");
		fuzzyOnly.setTitle("Trigramx Notes");
		fuzzyOnly.setTags(List.of("public", "broad", "narrow"));
		fuzzyOnly.setMetadata(Metadata.builder().expandedTags(List.of("public", "broad", "narrow")).build());
		refRepository.save(fuzzyOnly);

		assertThat(refRepository.count()).isEqualTo(RefService.FUZZY_CANDIDATE_LIMIT + 2);
		assertThat(refService.count(RefFilter.builder().query("broad").build())).isEqualTo(RefService.FUZZY_CANDIDATE_LIMIT + 2);

		// Narrow scope (< 3000 candidates): fuzzy active -> returns both exact full-text and fuzzy-only matches
		var narrowSql = SqlCapture.capture(() -> {
			var page = refService.page(
				RefFilter.builder().query("narrow").search("trigram").rankedOrder(true).build(),
				PageRequest.of(0, 10));
			assertThat(page.getContent()).extracting("url")
				.containsExactlyInAnyOrder(URL + "/pg-guide", URL + "/fuzzy-only");
		});
		assertThat(narrowSql).anySatisfy(s -> assertThat(s).containsIgnoringCase(isPostgres ? "<%" : "instr(lower("));

		// Broad scope (>= 3000 candidates): fuzzy skipped -> returns only exact full-text match
		var broadPage = new org.springframework.data.domain.Page[1];
		var broadSql = SqlCapture.capture(() -> {
			broadPage[0] = refService.page(
				RefFilter.builder().query("broad").search("trigram").rankedOrder(true).build(),
				PageRequest.of(0, 10));
		});
		assertThat(broadSql).noneSatisfy(s -> assertThat(s).containsIgnoringCase(isPostgres ? "<%" : "instr(lower("));
		assertThat(broadPage[0].getContent()).extracting("url")
			.containsExactly(URL + "/pg-guide");

		// count() applies the same gate
		assertThat(refService.count(RefFilter.builder().query("narrow").search("trigram").build())).isEqualTo(2);
		assertThat(refService.count(RefFilter.builder().query("broad").search("trigram").build())).isEqualTo(1);
	}

	@Test
	@jasper.DisabledOnSqlite
	void testGetPageRefSearchCommentTrimmedPostgres() {
		var ref = new Ref();
		ref.setUrl(URL + "/long-comment");
		ref.setTitle("Long Comment");
		ref.setComment("withinlimit " + "a".repeat(15000) + " beyondfifteenk");
		ref.setTags(List.of("public"));
		refRepository.save(ref);

		assertThat(refService.count(RefFilter.builder().search("withinlimit").build())).isEqualTo(1);
		assertThat(refService.count(RefFilter.builder().search("beyondfifteenk").build())).isZero();
	}

	@Test
	void testGetPageRefSearchFulltextRanksAboveSubstring() {
		var ref1 = new Ref();
		ref1.setUrl(URL + "/one");
		ref1.setTitle("Catalog");
		ref1.setTags(List.of("public"));
		refRepository.save(ref1);
		var ref2 = new Ref();
		ref2.setUrl(URL + "/two");
		ref2.setTitle("Cat");
		ref2.setTags(List.of("public"));
		refRepository.save(ref2);

		var page = refService.page(
			RefFilter.builder()
				.search("cat")
				.rankedOrder(true)
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getContent()).extracting("url").containsExactly(URL + "/two", URL + "/one");
	}

	@ParameterizedTest
	@ValueSource(strings = {"cat -dog", "cat\t-dog", "cat\n-dog"})
	@jasper.DisabledOnSqlite
	void testGetPageRefSearchWebsearchNegationPostgres(String search) {
		var ref1 = new Ref();
		ref1.setUrl(URL + "/cat");
		ref1.setTitle("Cat Guide");
		ref1.setTags(List.of("public"));
		refRepository.save(ref1);
		var ref2 = new Ref();
		ref2.setUrl(URL + "/cat-dog");
		ref2.setTitle("Cat and Dog Guide");
		ref2.setTags(List.of("public"));
		refRepository.save(ref2);

		var page = refService.page(
			RefFilter.builder()
				.search(search)
				.rankedOrder(true)
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements()).isEqualTo(1);
		assertThat(page.getContent().getFirst().getUrl()).isEqualTo(URL + "/cat");
	}

	@Test
	void testGetPageRefEndsTitle() {
		var ref1 = new Ref();
		ref1.setUrl(URL);
		ref1.setTitle("Title");
		ref1.setTags(List.of("public"));
		refRepository.save(ref1);
		var ref2 = new Ref();
		ref1.setTitle("Other");
		ref2.setUrl(URL + "2");
		ref2.setTags(List.of("public"));
		refRepository.save(ref2);

		var page = refService.page(
			RefFilter.builder()
				.endsTitle("Re: Title")
				.build(),
			PageRequest.of(0, 10));

		assertThat(page.getTotalElements())
			.isEqualTo(1);
		assertThat(page.getContent().getFirst().getUrl())
			.isEqualTo(URL);
	}

	@Test
	void testUpdateUntaggedRefFailed() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		refRepository.save(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setModified(ref.getModified());

		assertThatThrownBy(() -> refService.update(update))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	void testUpdateRefWithPublicTagFailed() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("public")));
		refRepository.save(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("public")));
		update.setModified(ref.getModified());

		assertThatThrownBy(() -> refService.update(update))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	void testUpdateRefWithUserTag() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("+user/tester")));
		refRepository.save(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("+user/tester")));
		update.setModified(ref.getModified());

		refService.update(update);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("Second");
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void testMoveResponsePublishedEarlier(boolean withObsoleteSource) {
		var source = new Ref();
		source.setUrl(URL);
		source.setPublished(Instant.parse("2020-01-01T00:00:00Z"));
		refService.create(source);

		if (withObsoleteSource) {
			var obsolete = new Ref();
			obsolete.setUrl(URL);
			obsolete.setOrigin("@archive");
			obsolete.setPublished(Instant.parse("2024-01-01T12:00:00Z"));
			obsolete.setMetadata(Metadata.builder().obsolete(true).build());
			refRepository.save(obsolete);
		}

		var response = new Ref();
		response.setUrl(URL + "response");
		response.setTags(new ArrayList<>(List.of("+user/tester")));
		response.setSources(List.of(URL));
		response.setPublished(Instant.parse("2024-01-01T12:00:00.001Z"));
		refService.create(response);
		var published = response.getPublished().minus(3, ChronoUnit.HOURS);
		response.setPublished(published);

		refService.update(response);

		assertThat(refRepository.findOneByUrlAndOrigin(response.getUrl(), "").orElseThrow().getPublished())
			.isEqualTo(published);
		assertThat(refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow().getPublished())
			.isEqualTo(source.getPublished());
	}

	@Test
	void testUpdateLockedRefFailed() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("locked", "+user/tester")));
		refRepository.save(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("+user/tester")));
		update.setModified(ref.getModified());

		assertThatThrownBy(() -> refService.update(update))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = "Admin")
	void testAdminUpdateLockedRefFailed() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("locked", "+user/tester")));
		refRepository.save(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("+user/tester")));
		update.setModified(ref.getModified());

		assertThatThrownBy(() -> refService.update(update))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	void testUpdateModifiedRefFailed() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("+user/tester")));
		refRepository.save(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("+user/tester")));
		update.setModified(ref.getModified().minusSeconds(60));

		assertThatThrownBy(() -> refService.update(update))
			.isInstanceOf(ModifiedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	void testUpdateRefWithReadableTagsFailed() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("custom"));
		userRepository.save(user);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("custom")));
		refRepository.save(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("custom")));
		update.setModified(ref.getModified());

		assertThatThrownBy(() -> refService.update(update))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	void testUpdateRemoteRefFailed() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("+custom"));
		user.setWriteAccess(List.of("+custom"));
		userRepository.save(user);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setOrigin("@remote");
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("+custom")));
		refRepository.save(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setOrigin("@remote");
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("+custom")));
		update.setModified(ref.getModified());

		assertThatThrownBy(() -> refService.update(update))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, "@remote"))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "@remote").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	void testUpdateRefWithWritableTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setWriteAccess(List.of("+custom"));
		userRepository.save(user);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("+custom")));
		refRepository.save(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("+custom")));
		update.setModified(ref.getModified());

		refService.update(update);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("Second");
	}

	@Test
	void testUpdateRefWithUnreadablePrivateTags() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("_secret")));
		refRepository.save(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setModified(ref.getModified());

		assertThatThrownBy(() -> refService.update(update))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	void testUpdateRefWithoutLoosingHiddenTags() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("+user/tester", "_secret")));
		refRepository.save(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("+user/tester", "custom")));
		update.setModified(ref.getModified());

		refService.update(update);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("Second");
		assertThat(fetched.getTags())
			.contains("+user/tester", "custom", "_secret");
	}

	@Test
	void testUpdateRefWithoutLoosingHiddenPlugins() {
		pluginRepository.save(getPlugin("_plugin/test"));
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("+user/tester", "_plugin/test")));
		ingest.create("", ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("+user/tester", "custom")));
		update.setModified(ref.getModified());

		refService.update(update);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("Second");
		assertThat(fetched.getTags())
			.contains("+user/tester", "custom", "_plugin/test");
		assertThat(fetched.getPlugins().has("_plugin/test"))
			.isTrue();
	}

	@Test
	void testUpdateRefWithoutLoosingProtectedPluginData() throws JsonProcessingException {
		pluginRepository.save(getPlugin("+plugin/test"));
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("+user/tester", "+plugin/test")));
		var mapper = new ObjectMapper();
		ref.setPlugins((ObjectNode) mapper.readTree("""
		{
			"+plugin/test": {
				"name": "bob",
				"age": 42
			}
		}"""));
		ingest.create("", ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("+user/tester", "+plugin/test", "custom")));
		update.setPlugins((ObjectNode) mapper.readTree("""
		{
			"+plugin/test": {
				"name": "charlie",
				"age": 100
			}
		}"""));
		update.setModified(ref.getModified());

		refService.update(update);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("Second");
		assertThat(fetched.getTags())
			.contains("+user/tester", "custom", "+plugin/test");
		assertThat(fetched.getPlugins().has("+plugin/test"))
			.isTrue();
		var plugin = fetched.getPlugin("+plugin/test");
		assertThat(plugin.get("name").textValue())
			.isEqualTo("bob");
		assertThat(plugin.get("age").numberValue())
			.isEqualTo(42);
	}

	@Test
	void testUpdateRefWithReadablePrivateTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("_secret"));
		userRepository.save(user);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("_secret")));
		refRepository.save(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setModified(ref.getModified());

		assertThatThrownBy(() -> refService.update(update))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	void testUpdateRefWithWritablePrivateTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setWriteAccess(List.of("_secret"));
		userRepository.save(user);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("_secret")));
		refRepository.save(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setModified(ref.getModified());

		refService.update(update);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("Second");
	}

	@Test
	void testUpdateRefCreatesMetadata() {
		var source = new Ref();
		source.setUrl(URL + "source");
		source.setTitle("Source");
		source.setTags(new ArrayList<>(List.of("+user/tester")));
		refService.create(source);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("+user/tester")));
		refService.create(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setSources(List.of(URL + "source"));
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("+user/tester")));
		update.setModified(ref.getModified());

		refService.update(update);

		assertThat(refRepository.existsByUrlAndOrigin(URL + "source", ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL + "source", "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("Source");
		assertThat(fetched.getMetadata().getResponses())
			.containsExactly(URL);
	}

	@Test
	void testUpdateRefCreatesMetadataWithoutInternal() {
		var source = new Ref();
		source.setUrl(URL + "source");
		source.setTitle("Source");
		source.setTags(new ArrayList<>(List.of("+user/tester")));
		refService.create(source);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("+user/tester", "internal")));
		refService.create(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setSources(List.of(URL + "source"));
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("+user/tester", "internal")));
		update.setModified(ref.getModified());

		refService.update(update);

		assertThat(refRepository.existsByUrlAndOrigin(URL + "source", ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL + "source", "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("Source");
		assertThat(fetched.getMetadata().getResponses())
			.isNull();
	}

	@Test
	void testUpdateRefUpdatesMetadata() {
		var source = new Ref();
		source.setUrl(URL + "source");
		source.setTitle("Source");
		source.setTags(new ArrayList<>(List.of("+user/tester")));
		refService.create(source);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setSources(List.of(URL + "source"));
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("+user/tester")));
		refService.create(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("+user/tester")));
		update.setModified(ref.getModified());

		refService.update(update);

		assertThat(refRepository.existsByUrlAndOrigin(URL + "source", ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL + "source", "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("Source");
		assertThat(fetched.getMetadata().getResponses())
			.isNull();
	}

	@Test
	void testUpdateRefCreatesPluginMetadata() {
		var plugin = new Plugin();
		plugin.setTag("plugin/comment");
		pluginRepository.save(plugin);
		var source = new Ref();
		source.setUrl(URL + "source");
		source.setTitle("Source");
		source.setTags(new ArrayList<>(List.of("+user/tester")));
		refService.create(source);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("+user/tester", "plugin/comment")));
		refService.create(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setSources(List.of(URL + "source"));
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("+user/tester", "plugin/comment")));
		update.setModified(ref.getModified());

		refService.update(update);

		assertThat(refRepository.existsByUrlAndOrigin(URL + "source", ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL + "source", "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("Source");
		assertThat(fetched.getMetadata().getResponses())
			.containsExactly(URL);
		assertThat(fetched.getMetadata().getPlugins().get("plugin/comment"))
			.isEqualTo(1);
	}

	@Test
	void testUpdateRefUpdatesPluginMetadata() {
		var source = new Ref();
		source.setUrl(URL + "source");
		source.setTitle("Source");
		source.setTags(new ArrayList<>(List.of("+user/tester")));
		refService.create(source);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setSources(List.of(URL + "source"));
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("+user/tester", "plugin/comment")));
		refService.create(ref);
		var update = new Ref();
		update.setUrl(URL);
		update.setTitle("Second");
		update.setTags(new ArrayList<>(List.of("+user/tester", "plugin/comment")));
		update.setModified(ref.getModified());

		refService.update(update);

		assertThat(refRepository.existsByUrlAndOrigin(URL + "source", ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL + "source", "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("Source");
		assertThat(fetched.getMetadata().getResponses())
			.isNull();
		assertThat(fetched.getMetadata().getPlugins())
			.isNullOrEmpty();
	}

	@Test
	void testDeleteUntaggedRef() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		refRepository.save(ref);

		assertThatThrownBy(() -> refService.delete(ref.getUrl(), ref.getOrigin()))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	void testDeleteRemoteRefFailed() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setOrigin("@remote");
		refRepository.save(ref);

		assertThatThrownBy(() -> refService.delete(ref.getUrl(), ref.getOrigin()))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, "@remote"))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "@remote").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	void testDeleteRefWithPublicTag() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("public")));
		refRepository.save(ref);

		assertThatThrownBy(() -> refService.delete(ref.getUrl(), ref.getOrigin()))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	void testDeleteRefWithUserTag() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("+user/tester")));
		refRepository.save(ref);

		refService.delete(ref.getUrl(), ref.getOrigin());

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isFalse();
	}

	@Test
	void testDeleteRefWithReadableTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("custom"));
		userRepository.save(user);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("custom")));
		refRepository.save(ref);

		assertThatThrownBy(() -> refService.delete(ref.getUrl(), ref.getOrigin()))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	void testDeleteRefWithWritableTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setWriteAccess(List.of("+custom"));
		userRepository.save(user);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("+custom")));
		refRepository.save(ref);

		refService.delete(ref.getUrl(), ref.getOrigin());

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isFalse();
	}

	@Test
	void testDeleteRefWithUnreadablePrivateTags() {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("_secret")));
		refRepository.save(ref);

		assertThatThrownBy(() -> refService.delete(ref.getUrl(), ref.getOrigin()))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	void testDeleteRefWithReadablePrivateTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setReadAccess(List.of("_secret"));
		userRepository.save(user);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("_secret")));
		refRepository.save(ref);

		assertThatThrownBy(() -> refService.delete(ref.getUrl(), ref.getOrigin()))
			.isInstanceOf(AccessDeniedException.class);

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isTrue();
		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getTitle())
			.isEqualTo("First");
	}

	@Test
	void testDeleteRefWithWritablePrivateTags() {
		var user = new User();
		user.setTag("+user/tester");
		user.setWriteAccess(List.of("_secret"));
		userRepository.save(user);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTitle("First");
		ref.setTags(new ArrayList<>(List.of("_secret")));
		refRepository.save(ref);

		refService.delete(ref.getUrl(), ref.getOrigin());

		assertThat(refRepository.existsByUrlAndOrigin(URL, ""))
			.isFalse();
	}

	@Test
	void testApplySortingSpec_WithNoSort() {
		// Create test refs
		var ref1 = new Ref();
		ref1.setUrl("https://example.com/1");
		ref1.setTags(new ArrayList<>(List.of("+user/tester")));
		refRepository.save(ref1);
		var ref2 = new Ref();
		ref2.setUrl("https://example.com/2");
		ref2.setTags(new ArrayList<>(List.of("+user/tester")));
		refRepository.save(ref2);

		var spec = RefSpec.sort(
			RefFilter.builder().build().spec(),
			PageRequest.of(0, 10));

		// Execute query to verify no exceptions
		var result = refRepository.findAll(spec, PageRequest.of(0, 10));
		assertThat(result.getContent()).hasSize(2);
	}

	@Test
	void testApplySortingSpec_WithJsonbSort() {
		// Create refs with metadata.plugins
		var ref1 = new Ref();
		ref1.setUrl("https://example.com/1");
		ref1.setTags(new ArrayList<>(List.of("+user/tester")));
		var metadata1 = new jasper.domain.Metadata();
		metadata1.setPlugins(new java.util.HashMap<>());
		metadata1.getPlugins().put("plugin/comment", 5L);
		ref1.setMetadata(metadata1);
		refRepository.save(ref1);

		var ref2 = new Ref();
		ref2.setUrl("https://example.com/2");
		ref2.setTags(new ArrayList<>(List.of("+user/tester")));
		var metadata2 = new jasper.domain.Metadata();
		metadata2.setPlugins(new java.util.HashMap<>());
		metadata2.getPlugins().put("plugin/comment", 10L);
		ref2.setMetadata(metadata2);
		refRepository.save(ref2);

		var pageable = PageRequest.of(0, 10, Sort.by(
			Sort.Order.desc("metadata->plugins->plugin/comment:num")));
		var spec = RefSpec.sort(
			RefFilter.builder().build().spec(),
			pageable);

		// Execute query to verify sorting works
		var result = refRepository.findAll(spec, PageRequest.ofSize(10));
		assertThat(result.getContent()).hasSize(2);
		// Verify descending order (10 before 5)
		assertThat(result.getContent().get(0).getUrl()).isEqualTo("https://example.com/2");
		assertThat(result.getContent().get(1).getUrl()).isEqualTo("https://example.com/1");
	}

	Ref refWithResponseCounts(String url, Long local, Long remote) {
		var ref = new Ref();
		ref.setUrl(url);
		ref.setTags(new ArrayList<>(List.of("+user/tester")));
		var metadata = new jasper.domain.Metadata();
		metadata.setPlugins(new java.util.HashMap<>());
		metadata.setRemotePlugins(new java.util.HashMap<>());
		if (local != null) metadata.getPlugins().put("plugin/comment", local);
		if (remote != null) metadata.getRemotePlugins().put("plugin/comment", remote);
		ref.setMetadata(metadata);
		return refRepository.save(ref);
	}

	@Test
	void testApplySortingSpec_WithResponseCountSortIsNumeric() {
		refWithResponseCounts("https://example.com/1", 9L, 9L);
		refWithResponseCounts("https://example.com/2", 10L, 100L);
		refWithResponseCounts("https://example.com/3", null, 20L);

		for (var column : List.of("metadata->plugins->plugin/comment", "metadata->remotePlugins->plugin/comment")) {
			var spec = RefSpec.sort(
				RefFilter.builder().build().spec(),
				PageRequest.of(0, 10, Sort.by(Sort.Order.desc(column))));
			var result = refRepository.findAll(spec, PageRequest.ofSize(10));
			assertThat(result.getContent()).extracting(Ref::getUrl).as(column).containsExactly(
				"https://example.com/2",
				column.contains("remote") ? "https://example.com/3" : "https://example.com/1",
				column.contains("remote") ? "https://example.com/1" : "https://example.com/3");
		}
	}

	@Test
	void testPluginResponseFilters() {
		refWithResponseCounts("https://example.com/1", 2L, 3L);
		refWithResponseCounts("https://example.com/2", null, 1L);
		refWithResponseCounts("https://example.com/3", null, null);
		var none = new Ref();
		none.setUrl("https://example.com/4");
		none.setTags(new ArrayList<>(List.of("+user/tester")));
		refRepository.save(none);

		assertThat(refRepository.findAll(RefFilter.builder().filter(List.of("metadata->plugins->plugin/comment/after/0")).build().spec()))
			.extracting(Ref::getUrl).containsExactlyInAnyOrder("https://example.com/1");
		assertThat(refRepository.findAll(RefFilter.builder().filter(List.of("metadata->plugins->plugin/comment/equals/0")).build().spec()))
			.extracting(Ref::getUrl).containsExactlyInAnyOrder("https://example.com/2", "https://example.com/3", "https://example.com/4");
		assertThat(refRepository.findAll(RefFilter.builder().filter(List.of("metadata->remotePlugins->plugin/comment/after/0")).build().spec()))
			.extracting(Ref::getUrl).containsExactlyInAnyOrder("https://example.com/1", "https://example.com/2");
	}

	@Test
	void testPrivatePluginResponseFiltersDenied() {
		for (var filter : List.of(
			RefFilter.builder().filter(List.of("metadata->plugins->_plugin/secret/after/0")).build(),
			RefFilter.builder().filter(List.of("metadata->plugins->_plugin/secret/equals/0")).build(),
			RefFilter.builder().filter(List.of("metadata->remotePlugins->_plugin/secret/after/0")).build())) {
			assertThatThrownBy(() -> refService.page(filter, PageRequest.of(0, 10)))
				.isInstanceOf(AccessDeniedException.class);
			assertThatThrownBy(() -> refService.count(filter))
				.isInstanceOf(AccessDeniedException.class);
		}
		assertThat(refService.count(RefFilter.builder().filter(List.of("metadata->remotePlugins->plugin/comment/after/0")).build()))
			.isZero();
	}

	@Test
	void testApplySortingSpec_WithPluginsSort() throws JsonProcessingException {
		// Create refs with plugins data containing contentLength
		var mapper = new ObjectMapper();
		var ref1 = new Ref();
		ref1.setUrl("https://example.com/1");
		ref1.setTags(new ArrayList<>(List.of("+user/tester")));
		ref1.setPlugins((ObjectNode) mapper.readTree("{\"_plugin/cache\": {\"contentLength\": 100}}"));
		refRepository.save(ref1);

		var ref2 = new Ref();
		ref2.setUrl("https://example.com/2");
		ref2.setTags(new ArrayList<>(List.of("+user/tester")));
		ref2.setPlugins((ObjectNode) mapper.readTree("{\"_plugin/cache\": {\"contentLength\": 200}}"));
		refRepository.save(ref2);

		var pageable = PageRequest.of(0, 10, org.springframework.data.domain.Sort.by(
			Sort.Order.desc("plugins->_plugin/cache->contentLength:num")));
		var spec = RefSpec.sort(
			RefFilter.builder().build().spec(),
			pageable);

		// Execute query to verify numeric sorting works
		var result = refRepository.findAll(spec, PageRequest.ofSize(10));
		assertThat(result.getContent()).hasSize(2);
		// Verify descending numeric order (200 before 100)
		assertThat(result.getContent().get(0).getUrl()).isEqualTo("https://example.com/2");
		assertThat(result.getContent().get(1).getUrl()).isEqualTo("https://example.com/1");
	}

	Ref refWithUrlTags(String url, String... tags) {
		var ref = new Ref();
		ref.setUrl(url);
		ref.setTags(new ArrayList<>(List.of(tags)));
		return refRepository.save(ref);
	}

	List<String> sortedUrls(Sort.Order order) {
		var spec = RefSpec.sort(
			RefFilter.builder().build().spec(),
			PageRequest.of(0, 10, Sort.by(order, Sort.Order.asc("url"))));
		return refRepository.findAll(spec, PageRequest.ofSize(10)).getContent().stream().map(Ref::getUrl).toList();
	}

	@Test
	void testApplySortingSpec_WithTagValueSort() {
		refWithUrlTags("https://example.com/1", "+user/tester", "plugin/duration/pt5m");
		refWithUrlTags("https://example.com/2", "plugin/duration", "plugin/duration/pt1m/extra", "plugin/duration/pt9m");
		refWithUrlTags("https://example.com/3", "+user/tester");
		refWithUrlTags("https://example.com/4", "plugin/durationx/pt0m", "plugin/duration/pt3m");

		assertThat(sortedUrls(Sort.Order.asc("tags->plugin/duration")))
			.containsExactly("https://example.com/3", "https://example.com/2", "https://example.com/4", "https://example.com/1");
		assertThat(sortedUrls(Sort.Order.desc("tags->plugin/duration")))
			.containsExactly("https://example.com/1", "https://example.com/4", "https://example.com/2", "https://example.com/3");
	}

	@Test
	void testApplySortingSpec_WithTagValueNumericSort() {
		refWithUrlTags("https://example.com/1", "plugin/progress/37/100");
		refWithUrlTags("https://example.com/2", "plugin/progress", "plugin/progress/100/100", "plugin/progress/5/100");
		refWithUrlTags("https://example.com/3", "+user/tester");
		refWithUrlTags("https://example.com/4", "plugin/progress/9/10");
		refWithUrlTags("https://example.com/5", "plugin/progress/abc");

		assertThat(sortedUrls(Sort.Order.desc("tags->plugin/progress:num")))
			.containsExactly("https://example.com/2", "https://example.com/1", "https://example.com/4", "https://example.com/3", "https://example.com/5");
	}

	@Test
	void testApplySortingSpec_WithTagValueDurationSort() {
		refWithUrlTags("https://example.com/1", "plugin/duration/pt10m25s");
		refWithUrlTags("https://example.com/2", "plugin/duration", "plugin/duration/pt1h/extra");
		refWithUrlTags("https://example.com/3", "+user/tester");
		refWithUrlTags("https://example.com/4", "plugin/duration/pt90m");
		refWithUrlTags("https://example.com/5", "plugin/duration/p1dt1.5s");
		refWithUrlTags("https://example.com/6", "plugin/duration/pt1x");
		refWithUrlTags("https://example.com/7", "plugin/duration/pt9m");

		assertThat(sortedUrls(Sort.Order.desc("tags->plugin/duration:dur")))
			.containsExactly("https://example.com/5", "https://example.com/4", "https://example.com/2", "https://example.com/1", "https://example.com/7", "https://example.com/3", "https://example.com/6");
	}

	@Test
	void testApplySortingSpec_WithInvalidTagValueSort() {
		refWithUrlTags("https://example.com/1", "plugin/progress/37/100");
		refWithUrlTags("https://example.com/2", "plugin/progress/5/100");

		assertThat(sortedUrls(Sort.Order.desc("tags->plugin/progress'; drop table ref; --")))
			.containsExactly("https://example.com/1", "https://example.com/2");
	}

	List<String> filteredUrls(RefFilter filter) {
		var spec = RefSpec.sort(filter.spec(), PageRequest.of(0, 10, Sort.by(Sort.Order.asc("url"))));
		return refRepository.findAll(spec, PageRequest.ofSize(10)).getContent().stream().map(Ref::getUrl).toList();
	}

	@Test
	void testTagValueFilter() {
		refWithUrlTags("https://example.com/1", "plugin/title/apple");
		refWithUrlTags("https://example.com/2", "plugin/title", "plugin/title/kiwi/extra");
		refWithUrlTags("https://example.com/3", "+user/tester");
		refWithUrlTags("https://example.com/4", "plugin/title/zebra");

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("tags->plugin/title/before/kiwi")).build()))
			.containsExactly("https://example.com/1");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("tags->plugin/title/after/apple")).build()))
			.containsExactly("https://example.com/2", "https://example.com/4");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("tags->plugin/title/after/apple", "tags->plugin/title/before/zebra")).build()))
			.containsExactly("https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("tags->plugin/title/equals/kiwi")).build()))
			.containsExactly("https://example.com/2");
	}

	@Test
	void testLengthFilter() {
		refWithUrlTags("https://example.com/1", "a");
		refWithUrlTags("https://example.com/2", "a", "b/c");
		refWithUrlTags("https://example.com/3", "a", "b", "c");

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("tags:len/equals/2")).build()))
			.containsExactly("https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("tags:len/after/1")).build()))
			.containsExactly("https://example.com/2", "https://example.com/3");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("origin:len/equals/0")).build()))
			.containsExactly("https://example.com/1", "https://example.com/2", "https://example.com/3");
	}

	@Test
	void testTagValueNumericFilter() {
		refWithUrlTags("https://example.com/1", "plugin/progress/37/100");
		refWithUrlTags("https://example.com/2", "plugin/progress", "plugin/progress/100/100");
		refWithUrlTags("https://example.com/3", "+user/tester");
		refWithUrlTags("https://example.com/4", "plugin/progress/9/10");
		refWithUrlTags("https://example.com/5", "plugin/progress/2.5");
		refWithUrlTags("https://example.com/6", "plugin/progress/x");
		refWithUrlTags("https://example.com/7", "plugin/progress/37abc");

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("tags->plugin/progress:num/before/37")).build()))
			.containsExactly("https://example.com/4", "https://example.com/5");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("tags->plugin/progress:num/equals/0")).build()))
			.isEmpty();
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("tags->plugin/progress:num/equals/37")).build()))
			.containsExactly("https://example.com/1");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("tags->plugin/progress:num/after/9")).build()))
			.containsExactly("https://example.com/1", "https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("tags->plugin/progress:num/after/2.5", "tags->plugin/progress:num/before/100")).build()))
			.containsExactly("https://example.com/1", "https://example.com/4");
	}

	@Test
	void testTagValueDurationFilter() {
		refWithUrlTags("https://example.com/1", "plugin/duration/pt10m25s");
		refWithUrlTags("https://example.com/2", "plugin/duration/pt1h/extra");
		refWithUrlTags("https://example.com/3", "+user/tester");
		refWithUrlTags("https://example.com/4", "plugin/duration/pt90m");
		refWithUrlTags("https://example.com/5", "plugin/duration/p1dt1.5s");
		refWithUrlTags("https://example.com/6", "plugin/duration/pt1x");

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("tags->plugin/duration:dur/before/pt1h")).build()))
			.containsExactly("https://example.com/1");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("tags->plugin/duration:dur/equals/pt0s")).build()))
			.isEmpty();
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("tags->plugin/duration:dur/after/pt60m")).build()))
			.containsExactly("https://example.com/4", "https://example.com/5");
	}

	@Test
	void testInvalidTagValueFilter() {
		assertThatThrownBy(() -> RefFilter.builder().filter(List.of("tags->plugin/progress:num/before/abc")).build().spec())
			.isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> RefFilter.builder().filter(List.of("tags->plugin/duration:dur/after/pt1x")).build().spec())
			.isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> RefFilter.builder().filter(List.of("plugin")).build().spec())
			.isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> RefFilter.builder().filter(List.of("plugin/progress/after/50:num")).build().spec())
			.isInstanceOf(InvalidQueryException.class);
	}

	Ref refWithUrlPlugins(String url, String plugins) throws JsonProcessingException {
		var ref = new Ref();
		ref.setUrl(url);
		ref.setTags(new ArrayList<>(List.of("+user/tester")));
		if (plugins != null) ref.setPlugins((ObjectNode) new ObjectMapper().readTree(plugins));
		return refRepository.save(ref);
	}

	@Test
	void testPluginValueFilter() throws JsonProcessingException {
		refWithUrlPlugins("https://example.com/1", "{\"plugin/test\": {\"style\": {\"color\": \"blue\"}}}");
		refWithUrlPlugins("https://example.com/2", "{\"plugin/test\": {\"style\": {\"color\": \"green\"}}}");
		refWithUrlPlugins("https://example.com/3", null);
		refWithUrlPlugins("https://example.com/4", "{\"plugin/test\": {\"style\": {}}}");
		refWithUrlPlugins("https://example.com/5", "{\"plugin/test\": {\"style\": {\"color\": \"red\"}}}");

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->style->color/before/green")).build()))
			.containsExactly("https://example.com/1");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->style->color/after/blue")).build()))
			.containsExactly("https://example.com/2", "https://example.com/5");
		assertThat(filteredUrls(RefFilter.builder()
				.filter(List.of("plugins->plugin/test->style->color/after/blue", "plugins->plugin/test->style->color/before/red")).build()))
			.containsExactly("https://example.com/2");
	}

	List<String> sortedUrls(String column, Sort.Direction direction, RefFilter filter) {
		var spec = RefSpec.sort(filter.spec(), PageRequest.of(0, 10, Sort.by(new Sort.Order(direction, column), Sort.Order.asc("url"))));
		return refRepository.findAll(spec, PageRequest.ofSize(10)).getContent().stream().map(Ref::getUrl).toList();
	}

	@Test
	void testPluginValueSortMissingValues() throws JsonProcessingException {
		refWithUrlPlugins("https://example.com/1", "{\"plugin/test\": {\"n\": 5, \"s\": \"b\", \"ids\": [1, 2]}}");
		refWithUrlPlugins("https://example.com/2", null);
		refWithUrlPlugins("https://example.com/3", "{\"plugin/test\": {\"n\": 0, \"s\": \"\", \"ids\": []}}");
		refWithUrlPlugins("https://example.com/4", "{\"plugin/test\": {\"n\": -3, \"s\": \"a\", \"ids\": [1]}}");
		refWithUrlPlugins("https://example.com/5", "{\"plugin/test\": {\"n\": \"x\", \"s\": 1, \"ids\": \"x\"}}");
		var none = RefFilter.builder().build();

		// Missing values and values of the wrong type sort first ascending and last descending
		assertThat(sortedUrls("plugins->plugin/test->n:num", Sort.Direction.ASC, none))
			.containsExactly("https://example.com/2", "https://example.com/5", "https://example.com/4", "https://example.com/3", "https://example.com/1");
		assertThat(sortedUrls("plugins->plugin/test->n:num", Sort.Direction.DESC, none))
			.containsExactly("https://example.com/1", "https://example.com/3", "https://example.com/4", "https://example.com/2", "https://example.com/5");
		assertThat(sortedUrls("plugins->plugin/test->ids:len", Sort.Direction.ASC, none))
			.containsExactly("https://example.com/2", "https://example.com/5", "https://example.com/3", "https://example.com/4", "https://example.com/1");
		assertThat(sortedUrls("plugins->plugin/test->s", Sort.Direction.DESC, none))
			.containsExactly("https://example.com/1", "https://example.com/4", "https://example.com/5", "https://example.com/3", "https://example.com/2");

		// A filter is a slice of the sort: the rows after the last value of a page, without missing values
		assertThat(sortedUrls("plugins->plugin/test->n:num", Sort.Direction.DESC, RefFilter.builder().filter(List.of("plugins->plugin/test->n:num/before/5")).build()))
			.containsExactly("https://example.com/3", "https://example.com/4");
		assertThat(sortedUrls("plugins->plugin/test->ids:len", Sort.Direction.ASC, RefFilter.builder().filter(List.of("plugins->plugin/test->ids:len/after/0")).build()))
			.containsExactly("https://example.com/4", "https://example.com/1");
	}

	@Test
	void testPluginValueFilterTextPrefix() throws JsonProcessingException {
		refWithUrlPlugins("https://example.com/1", "{\"plugin/test\": {\"name\": \"apple\"}}");
		refWithUrlPlugins("https://example.com/2", "{\"plugin/test\": {\"name\": \"banana\"}}");
		refWithUrlPlugins("https://example.com/3", "{\"plugin/test\": {\"name\": \"cherry\"}}");

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->name/after/b")).build()))
			.containsExactly("https://example.com/2", "https://example.com/3");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->name/before/b")).build()))
			.containsExactly("https://example.com/1");
	}

	@Test
	void testPluginValueNumericFilter() throws JsonProcessingException {
		refWithUrlPlugins("https://example.com/1", "{\"_plugin/cache\": {\"contentLength\": 100}}");
		refWithUrlPlugins("https://example.com/2", "{\"_plugin/cache\": {\"contentLength\": 20}}");
		refWithUrlPlugins("https://example.com/3", null);
		refWithUrlPlugins("https://example.com/4", "{\"_plugin/cache\": {\"contentLength\": 2.5}}");
		refWithUrlPlugins("https://example.com/5", "{\"_plugin/cache\": {\"contentLength\": -3}}");

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->_plugin/cache->contentLength:num/before/20")).build()))
			.containsExactly("https://example.com/4", "https://example.com/5");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->_plugin/cache->contentLength:num/after/3")).build()))
			.containsExactly("https://example.com/1", "https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->_plugin/cache->contentLength:num/after/-3.5")).build()))
			.containsExactly("https://example.com/1", "https://example.com/2", "https://example.com/4", "https://example.com/5");
	}

	@Test
	void testPluginValueNumericFilterLimits() throws JsonProcessingException {
		refWithUrlPlugins("https://example.com/1", "{\"plugin/test\": {\"size\": 1e31, \"items\": [1e31]}}");
		refWithUrlPlugins("https://example.com/2", "{\"plugin/test\": {\"size\": 1e-31, \"items\": [1e-31]}}");
		refWithUrlPlugins("https://example.com/3", "{\"plugin/test\": {\"size\": -1e31, \"items\": [-1e31]}}");

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->size:num/after/999999999999999999999999999999")).build()))
			.containsExactly("https://example.com/1");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->size:num/after/0")).build()))
			.containsExactly("https://example.com/1", "https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->size:num/before/0.000000000000000000000000000001")).build()))
			.containsExactly("https://example.com/2", "https://example.com/3");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->items[0]:num/before/-999999999999999999999999999999")).build()))
			.containsExactly("https://example.com/3");
	}

	@Test
	void testPluginValueLengthFilter() throws JsonProcessingException {
		refWithUrlPlugins("https://example.com/1", "{\"plugin/test\": {\"ids\": [\"a\"]}}");
		refWithUrlPlugins("https://example.com/2", "{\"plugin/test\": {\"ids\": [\"a\", \"b\", \"c\"]}}");
		refWithUrlPlugins("https://example.com/3", null);
		refWithUrlPlugins("https://example.com/4", "{\"plugin/test\": {\"ids\": []}}");

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->ids:len/after/0")).build()))
			.containsExactly("https://example.com/1", "https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->ids:len/before/3")).build()))
			.containsExactly("https://example.com/1", "https://example.com/4");
	}

	@Test
	void testPluginValuePrimitiveFilter() throws JsonProcessingException {
		refWithUrlPlugins("https://example.com/1", "{\"plugin/score\": 100, \"plugin/name\": \"kiwi\"}");
		refWithUrlPlugins("https://example.com/2", "{\"plugin/score\": 20, \"plugin/name\": \"apple\"}");
		refWithUrlPlugins("https://example.com/3", null);
		refWithUrlPlugins("https://example.com/4", "{\"plugin/score\": -3.5}");

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/score:num/before/20")).build()))
			.containsExactly("https://example.com/4");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/score:num/after/-4")).build()))
			.containsExactly("https://example.com/1", "https://example.com/2", "https://example.com/4");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/name/after/banana")).build()))
			.containsExactly("https://example.com/1");
	}

	@Test
	void testPluginValueIndexedFilter() throws JsonProcessingException {
		refWithUrlPlugins("https://example.com/1", "{\"plugin/test\": {\"items\": [{\"score\": 3, \"color\": \"blue\"}], \"groups\": [[1, 2, 3]]}}");
		refWithUrlPlugins("https://example.com/2", "{\"plugin/test\": {\"items\": [{\"score\": 10, \"color\": \"red\"}], \"groups\": [[1]]}}");
		refWithUrlPlugins("https://example.com/3", null);
		refWithUrlPlugins("https://example.com/4", "{\"plugin/test\": {\"items\": [\"blue\"]}}");

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->items[0]->score:num/before/5")).build()))
			.containsExactly("https://example.com/1");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->items[0]->color/after/green")).build()))
			.containsExactly("https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->groups[0]:len/after/2")).build()))
			.containsExactly("https://example.com/1");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->groups[0]:len/before/2")).build()))
			.containsExactly("https://example.com/2");
	}

	@Test
	void testPluginValueIndexedTerminalFilter() throws JsonProcessingException {
		refWithUrlPlugins("https://example.com/1", "{\"plugin/test\": {\"items\": [true]}}");
		refWithUrlPlugins("https://example.com/2", "{\"plugin/test\": {\"items\": [5]}}");
		refWithUrlPlugins("https://example.com/3", "{\"plugin/test\": {\"items\": [\"b\"]}}");

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->items[0]:num/after/0")).build()))
			.containsExactly("https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->items[0]/after/3")).build()))
			.containsExactly("https://example.com/1", "https://example.com/2", "https://example.com/3");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->items[0]/after/s")).build()))
			.containsExactly("https://example.com/1");
	}

	@Test
	void testPluginValueFilterWrongType() throws JsonProcessingException {
		refWithUrlPlugins("https://example.com/1", "{\"plugin/test\": {\"size\": \"big\", \"items\": \"none\", \"groups\": [null]}}");
		refWithUrlPlugins("https://example.com/2", "{\"plugin/test\": {\"size\": 5, \"items\": [1, 2], \"groups\": [[1]]}}");
		refWithUrlPlugins("https://example.com/3", "{\"plugin/test\": {\"size\": null, \"items\": null, \"groups\": [{\"a\": 1}]}}");
		refWithUrlPlugins("https://example.com/4", "{\"plugin/test\": {\"size\": \"1.2.3\"}}");
		refWithUrlPlugins("https://example.com/5", "{\"plugin/test\": {\"size\": \"2e\"}}");
		refWithUrlPlugins("https://example.com/6", "{\"plugin/test\": {\"size\": \"-2.5e1\"}}");
		refWithUrlPlugins("https://example.com/7", "{\"plugin/test\": {\"size\": true}}");
		refWithUrlPlugins("https://example.com/8", "{\"plugin/test\": {\"items\": \"[1,2]\", \"groups\": \"[[1]]\", \"nested\": \"{\\\"score\\\": 1}\"}}");
		refWithUrlPlugins("https://example.com/9", "{\"plugin/test\": {\"nested\": {\"score\": 1}}}");

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->size:num/before/10")).build()))
			.containsExactly("https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->size:num/after/0")).build()))
			.containsExactly("https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->items:len/before/3")).build()))
			.containsExactly("https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->groups[0]:len/before/3")).build()))
			.containsExactly("https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->nested->score:num/before/5")).build()))
			.containsExactly("https://example.com/9");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("plugins->plugin/test->size->x/before/z")).build()))
			.isEmpty();
	}

	@Test
	void testInvalidPluginValueFilter() {
		assertThatThrownBy(() -> RefFilter.builder().filter(List.of("plugins->plugin/test->size:num/before/abc")).build().spec())
			.isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> RefFilter.builder().filter(List.of("plugins->plugin/test->ids:len/after/-1")).build().spec())
			.isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> RefFilter.builder().filter(List.of("custom->size/after/1")).build().spec())
			.isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> RefFilter.builder().filter(List.of("plugin/after/test->size")).build().spec())
			.isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> RefFilter.builder().filter(List.of("plugins->plugin/test->it's/after/1")).build().spec())
			.isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> RefFilter.builder().filter(List.of("plugin/after/test->size:num=1")).build().spec())
			.isInstanceOf(InvalidQueryException.class);
	}

	Ref refWithSchemaPlugin(String defaults) throws JsonProcessingException {
		var mapper = new ObjectMapper();
		var plugin = new Plugin();
		plugin.setTag("plugin/test");
		plugin.setSchema((ObjectNode) mapper.readTree("""
		{
			"optionalProperties": {
				"style": {
					"optionalProperties": {
						"color": { "type": "string" },
						"size": { "type": "int32" }
					}
				}
			}
		}"""));
		if (defaults != null) plugin.setDefaults(mapper.readTree(defaults));
		pluginRepository.save(plugin);
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of("+user/tester", "plugin/test")));
		ingest.create("", ref);
		return ref;
	}

	void assertPatchFailsUnchanged(Ref ref, String patch) throws Exception {
		var before = refRepository.findOneByUrlAndOrigin(URL, "").get();

		var jsonPatch = new ObjectMapper().readValue(patch, JsonPatch.class);
		assertThatThrownBy(() -> refService.patch(URL, "", ref.getModified(), jsonPatch))
			.isInstanceOf(InvalidPatchException.class);

		var after = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(after.getPlugins()).isEqualTo(before.getPlugins());
		assertThat(after.getModified()).isEqualTo(before.getModified());
	}

	@Test
	void testPatchCannotRetargetUrl() throws Exception {
		var mine = new Ref();
		mine.setUrl(URL);
		mine.setTags(new ArrayList<>(List.of("+user/tester")));
		ingest.create("", mine);
		var victim = new Ref();
		victim.setUrl(URL + "victim");
		victim.setTitle("Victim");
		victim.setTags(new ArrayList<>(List.of("public")));
		ingest.create("", victim);

		var patch = new ObjectMapper().readValue("""
			[{"op": "replace", "path": "/url", "value": "%svictim"},
			 {"op": "replace", "path": "/title", "value": "Pwned"}]""".formatted(URL), JsonPatch.class);
		assertThatThrownBy(() -> refService.patch(URL, "", victim.getModified(), patch))
			.isInstanceOf(InvalidPatchException.class);

		assertThat(refRepository.findOneByUrlAndOrigin(URL + "victim", "").get().getTitle())
			.isEqualTo("Victim");
	}

	@Test
	void testPatchNestedAddIntoDefaultsParent() throws Exception {
		var ref = refWithSchemaPlugin("{\"style\": {\"color\": \"blue\"}}");
		var mapper = new ObjectMapper();

		refService.patch(URL, "", ref.getModified(), mapper.readValue("""
			[{"op": "add", "path": "/plugins/plugin~1test/style/size", "value": 2}]""", JsonPatch.class));

		var fetched = refRepository.findOneByUrlAndOrigin(URL, "").get();
		assertThat(fetched.getPlugin("plugin/test"))
			.isEqualTo(mapper.readTree("{\"style\": {\"color\": \"blue\", \"size\": 2}}"));
	}

	@Test
	void testPatchNestedAddIntoSchemaPluginWithoutDefaultsFails() throws Exception {
		var ref = refWithSchemaPlugin(null);

		assertPatchFailsUnchanged(ref, """
			[{"op": "add", "path": "/plugins/plugin~1test/style/size", "value": 2}]""");
	}

	@Test
	void testPatchAddNullThenNestedAddFails() throws Exception {
		var ref = refWithSchemaPlugin("{\"style\": {\"color\": \"blue\"}}");

		assertPatchFailsUnchanged(ref, """
			[
				{"op": "add", "path": "/plugins/plugin~1test", "value": null},
				{"op": "add", "path": "/plugins/plugin~1test/style", "value": {}}
			]""");
	}

	Ref saveWithUserUrl(String url, String userUrl) {
		var ref = new Ref();
		ref.setUrl(url);
		ref.setTags(new ArrayList<>(List.of("public")));
		ref.setMetadata(Metadata.builder()
			.userUrls(new HashMap<>(Map.of("+plugin/user/run", List.of(userUrl))))
			.build());
		return refRepository.save(ref);
	}

	@Test
	void testUserUrlsMatchDefaultOriginUser() {
		saveWithUserUrl(URL, "tag:/user/tester?url=" + URL);
		saveWithUserUrl(URL + 2, "tag:/user/tester@other?url=" + URL + 2);

		assertThat(refService.get(URL, "").getMetadata().getUserUrls())
			.containsExactly("+plugin/user/run");
		assertThat(refService.get(URL + 2, "").getMetadata().getUserUrls())
			.isNullOrEmpty();
	}

	@Test
	void testUserResponseFilterMatchesDefaultOriginUser() {
		saveWithUserUrl(URL, "tag:/user/tester?url=" + URL);
		saveWithUserUrl(URL + 2, "tag:/user/tester@other?url=" + URL + 2);

		assertThat(refService.page(
				RefFilter.builder().userResponse(List.of("+plugin/user/run")).build(),
				PageRequest.of(0, 10)).getContent())
			.extracting(r -> r.getUrl())
			.containsExactly(URL);
		assertThat(refService.page(
				RefFilter.builder().noUserResponse(List.of("+plugin/user/run")).build(),
				PageRequest.of(0, 10)).getContent())
			.extracting(r -> r.getUrl())
			.containsExactly(URL + 2);
	}

	Ref refWithMetadata(String url, Metadata metadata) {
		var ref = new Ref();
		ref.setUrl(url);
		ref.setTags(new ArrayList<>(List.of("+user/tester")));
		ref.setMetadata(metadata);
		return refRepository.save(ref);
	}

	@Test
	void testResponseCountFilter() {
		refWithMetadata("https://example.com/1", Metadata.builder().plugins(new HashMap<>(Map.of("plugin/comment", 3L))).build());
		refWithMetadata("https://example.com/2", Metadata.builder().plugins(new HashMap<>(Map.of("plugin/comment", 12L))).build());
		refWithMetadata("https://example.com/3", Metadata.builder().build());
		refWithMetadata("https://example.com/4", Metadata.builder().remotePlugins(new HashMap<>(Map.of("plugin/user/read", 11L))).build());
		refWithMetadata("https://example.com/5", Metadata.builder().remotePlugins(new HashMap<>(Map.of("plugin/user/read", 10L))).build());

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("metadata->plugins->plugin/comment/after/10")).build()))
			.containsExactly("https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("metadata->plugins->plugin/comment:num/after/2")).build()))
			.containsExactly("https://example.com/1", "https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("metadata->plugins->plugin/comment/before/4")).build()))
			.containsExactly("https://example.com/1", "https://example.com/3", "https://example.com/4", "https://example.com/5");
		assertThat(filteredUrls(RefFilter.builder()
				.filter(List.of("metadata->plugins->plugin/comment/after/0", "metadata->plugins->plugin/comment/before/12")).build()))
			.containsExactly("https://example.com/1");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("metadata->remotePlugins->plugin/user/read/after/10")).build()))
			.containsExactly("https://example.com/4");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("metadata->remotePlugins->plugin/user/read/after/9.5")).build()))
			.containsExactly("https://example.com/4", "https://example.com/5");
	}

	@Test
	void testInvalidResponseCountFilter() {
		assertThatThrownBy(() -> RefFilter.builder().filter(List.of("metadata->plugins->plugin/comment/after/abc")).build().spec())
			.isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> RefFilter.builder().filter(List.of("metadata->plugins->plugin/comment:len/after/1")).build().spec())
			.isInstanceOf(InvalidQueryException.class);
		assertThatThrownBy(() -> RefFilter.builder().filter(List.of("metadata->plugins->plugin/comment->x/after/1")).build().spec())
			.isInstanceOf(InvalidQueryException.class);
	}

	@Test
	void testResponseCountFilterPrivatePluginFailed() {
		refWithMetadata("https://example.com/1", Metadata.builder().plugins(new HashMap<>(Map.of("_plugin/secret", 3L))).build());

		assertThatThrownBy(() -> refService.page(
				RefFilter.builder().filter(List.of("metadata->plugins->_plugin/secret/after/1")).build(),
				PageRequest.of(0, 10)))
			.isInstanceOf(AccessDeniedException.class);
		assertThatThrownBy(() -> refService.count(
				RefFilter.builder().filter(List.of("metadata->remotePlugins->_plugin/secret/before/1")).build()))
			.isInstanceOf(AccessDeniedException.class);
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = {"MOD"})
	void testResponseCountFilterPrivatePlugin() {
		refWithMetadata("https://example.com/1", Metadata.builder().plugins(new HashMap<>(Map.of("_plugin/secret", 3L))).build());

		assertThat(refService.page(
				RefFilter.builder().filter(List.of("metadata->plugins->_plugin/secret/after/1")).build(),
				PageRequest.of(0, 10)).getContent())
			.extracting(r -> r.getUrl())
			.containsExactly("https://example.com/1");
	}

	@Test
	void testNewResponseAndReactionFilter() {
		var t1 = Instant.parse("2026-01-01T00:00:00.123456789Z");
		var t2 = Instant.parse("2026-01-01T00:00:00.5Z");
		var t3 = Instant.parse("2026-01-01T00:00:01Z");
		refWithMetadata("https://example.com/1", Metadata.builder().newResponse(Metadata.timestamp(t1)).newReaction(Metadata.timestamp(t3)).build());
		refWithMetadata("https://example.com/2", Metadata.builder().newResponse(Metadata.timestamp(t2)).build());
		refWithMetadata("https://example.com/3", Metadata.builder().newResponse(Metadata.timestamp(t3)).newReaction(Metadata.timestamp(t1)).build());
		refWithMetadata("https://example.com/4", Metadata.builder().build());

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("metadata->newResponse/after/" + t2)).build()))
			.containsExactly("https://example.com/3");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("metadata->newResponse/after/" + Instant.parse("2026-01-01T00:00:00.1Z"))).build()))
			.containsExactly("https://example.com/1", "https://example.com/2", "https://example.com/3");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("metadata->newResponse/before/" + t2)).build()))
			.containsExactly("https://example.com/1");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("metadata->newResponse/before/" + Instant.parse("2026-01-01T00:00:00.9Z"))).build()))
			.containsExactly("https://example.com/1", "https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("metadata->newReaction/after/" + t2)).build()))
			.containsExactly("https://example.com/1");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("metadata->newReaction/before/" + t2)).build()))
			.containsExactly("https://example.com/3");
	}

	@Test
	void testResponseBeforeAfterIgnoresMetadataModified() {
		refWithMetadata("https://example.com/1", Metadata.builder().modified("2026-01-03T00:00:00Z").newResponse(Metadata.timestamp(Instant.parse("2026-01-01T00:00:00Z"))).build());
		refWithMetadata("https://example.com/2", Metadata.builder().modified("2026-01-01T00:00:00Z").newResponse(Metadata.timestamp(Instant.parse("2026-01-02T00:00:00Z"))).build());
		refWithMetadata("https://example.com/3", Metadata.builder().modified("2026-01-02T00:00:00Z").newResponse(Metadata.timestamp(Instant.parse("2026-01-03T00:00:00Z"))).build());

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("metadata->newResponse/after/" + Instant.parse("2026-01-01T12:00:00Z"))).build()))
			.containsExactly("https://example.com/2", "https://example.com/3");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("metadata->newResponse/before/" + Instant.parse("2026-01-02T12:00:00Z"))).build()))
			.containsExactly("https://example.com/1", "https://example.com/2");
	}

	@Test
	void testCreatedFilter() {
		var ref1 = refWithMetadata("https://example.com/1", null);
		var ref2 = refWithMetadata("https://example.com/2", null);
		var c1 = refRepository.findOneByUrlAndOrigin(ref1.getUrl(), "").orElseThrow().getCreated();
		var c2 = refRepository.findOneByUrlAndOrigin(ref2.getUrl(), "").orElseThrow().getCreated();

		assertThat(filteredUrls(RefFilter.builder().filter(List.of("created/after/" + c1)).build()))
			.containsExactly("https://example.com/2");
		assertThat(filteredUrls(RefFilter.builder().filter(List.of("created/before/" + c2)).build()))
			.containsExactly("https://example.com/1");
	}
}
