package jasper.component.script;

import jasper.IntegrationTest;
import jasper.domain.Metadata;
import jasper.domain.Ref;
import jasper.repository.RefRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@IntegrationTest
public class DeltaRegenIT {

	@Autowired
	ScriptDefaults scriptDefaults;

	@Autowired
	RefRepository refRepository;

	static final String URL = "https://www.example.com/";

	@BeforeEach
	void init() {
		refRepository.deleteAll();
	}

	Ref ref(String origin, Metadata metadata, String... tags) {
		var ref = new Ref();
		ref.setUrl(URL);
		ref.setOrigin(origin);
		ref.setTags(new ArrayList<>(List.of(tags)));
		ref.setMetadata(metadata);
		return refRepository.save(ref);
	}

	@Test
	void testRemovesTagAndFlagsRegen() {
		var ref = ref("", Metadata.builder()
			.modified("2026-01-01T00:00:00Z")
			.responses(List.of("https://www.example.com/response"))
			.build(), "public", "_plugin/delta/regen");

		scriptDefaults.runScript(ref, "_plugin/delta/regen");

		var result = refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow();
		assertThat(result.getTags()).containsExactly("public");
		assertThat(result.getMetadata().isRegen()).isTrue();
		assertThat(result.getMetadata().getResponses()).containsExactly("https://www.example.com/response");
		assertThat(refRepository.getRefBackfill("")).get()
			.extracting(Ref::getUrl)
			.isEqualTo(URL);
	}

	@Test
	void testNullMetadata() {
		var ref = ref("", null, "public", "_plugin/delta/regen");

		scriptDefaults.runScript(ref, "_plugin/delta/regen");

		var result = refRepository.findOneByUrlAndOrigin(URL, "").orElseThrow();
		assertThat(result.getTags()).containsExactly("public");
		assertThat(refRepository.getRefBackfill("")).get()
			.extracting(Ref::getUrl)
			.isEqualTo(URL);
	}

	@Test
	void testOnlyAffectsOrigin() {
		ref("@other", Metadata.builder().modified("2026-01-01T00:00:00Z").build(), "public", "_plugin/delta/regen");
		var ref = ref("@test", Metadata.builder().modified("2026-01-01T00:00:00Z").build(), "public", "_plugin/delta/regen");

		scriptDefaults.runScript(ref, "_plugin/delta/regen");

		var result = refRepository.findOneByUrlAndOrigin(URL, "@test").orElseThrow();
		assertThat(result.getTags()).containsExactly("public");
		assertThat(result.getMetadata().isRegen()).isTrue();
		var other = refRepository.findOneByUrlAndOrigin(URL, "@other").orElseThrow();
		assertThat(other.getTags()).contains("_plugin/delta/regen");
		assertThat(other.getMetadata().isRegen()).isFalse();
	}
}
