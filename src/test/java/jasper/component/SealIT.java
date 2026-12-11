package jasper.component;

import jasper.IntegrationTest;
import jasper.config.Props;
import jasper.domain.Ref;
import jasper.domain.proj.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.test.context.support.WithAnonymousUser;
import org.springframework.security.test.context.support.WithMockUser;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
public class SealIT {

	@Autowired
	Seal seal;

	@Autowired
	Props props;

	@Autowired
	ConfigCache configCache;

	static final String URL = "https://www.example.com/";

	Ref sealed(String... tags) {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setTags(new ArrayList<>(List.of(tags)));
		seal.strip(ref);
		seal.audit(ref);
		return ref;
	}

	Ref allSeals() {
		return sealed("+user/tester", "seal", "+seal", "_seal", "_moderated", "plugin/qc");
	}

	@Test
	void testSystemEditKeepsUserAuditSeal() {
		var ref = sealed("public", "_seal/user/tester", "_seal/system/20200101t000000z");

		assertThat(ref.getTags()).hasSize(3);
		assertThat(ref.getTags()).startsWith("public", "_seal/user/tester");
		assertThat(ref.getTags().get(2))
			.matches("_seal/system/\\d{8}t\\d{6}z")
			.matches(Tag.REGEX);
	}

	@Test
	void testSystemSealIncludesWorker() {
		props.setWorker("Jasper-Worker-1");
		try {
			var ref = sealed("public", "_seal/system/20200101t000000z");

			assertThat(ref.getTags()).hasSize(2);
			assertThat(ref.getTags().get(1))
				.matches("_seal/system/jasper\\.worker\\.1/\\d{8}t\\d{6}z")
				.matches(Tag.REGEX);
		} finally {
			props.setWorker(null);
		}
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = {"USER"})
	void testAuditDisabled() {
		props.getOverride().getServer().setAudit(false);
		configCache.clearTemplateCache();
		try {
			assertThat(sealed("public", "seal", "_seal/user/other").getTags())
				.containsExactly("public");
			props.getOverride().getServer().setAudit(null);
			configCache.clearTemplateCache();
			assertThat(sealed("public", "seal", "_seal/user/other").getTags())
				.containsExactly("public");
		} finally {
			props.getOverride().getServer().setAudit(true);
			configCache.clearTemplateCache();
		}
	}

	@Test
	void testNoUserKeepsSeals() {
		// Without a user this is a system edit, which keeps all seals
		assertThat(allSeals().getTags())
			.contains("+user/tester", "seal", "+seal", "_seal", "_moderated", "plugin/qc");
	}

	@Test
	@WithAnonymousUser
	void testAnonymousEditStripsSealsWithoutAudit() {
		var ref = sealed("public", "seal", "_seal/user/other", "_seal/system/20200101t000000z");

		assertThat(ref.getTags()).containsExactly("public");
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = {"USER"})
	void testUserRole() {
		// With USER role (not MOD or EDITOR), all mod and editor seals should be removed
		assertThat(allSeals().getTags())
			.contains("+user/tester", "_seal/user/tester")
			.doesNotContain("seal", "+seal", "_seal", "_moderated", "plugin/qc");
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = {"MOD"})
	void testModRole() {
		// With MOD role, due to role hierarchy MOD > EDITOR, both mod and editor seals are kept,
		// but cursor seals can only be kept by admins
		assertThat(allSeals().getTags())
			.contains("+user/tester", "_moderated", "plugin/qc", "_seal/user/tester")
			.doesNotContain("seal", "+seal", "_seal");
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = {"EDITOR"})
	void testEditorRole() {
		// With EDITOR role (but not MOD), editor seals are kept but mod seals are removed
		assertThat(allSeals().getTags())
			.contains("+user/tester", "plugin/qc", "_seal/user/tester")
			.doesNotContain("seal", "+seal", "_seal", "_moderated");
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = {"MOD", "EDITOR"})
	void testModAndEditorRoles() {
		// With both MOD and EDITOR roles, mod and editor seals are kept, but not cursor seals
		assertThat(allSeals().getTags())
			.contains("+user/tester", "_moderated", "plugin/qc", "_seal/user/tester")
			.doesNotContain("seal", "+seal", "_seal");
	}

	@Test
	@WithMockUser(value = "+user/tester", roles = {"ADMIN"})
	void testAdminRole() {
		assertThat(allSeals().getTags())
			.contains("+user/tester", "seal", "+seal", "_seal", "_moderated", "plugin/qc", "_seal/user/tester");
	}
}
