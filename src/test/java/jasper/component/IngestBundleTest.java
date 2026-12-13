package jasper.component;

import jasper.component.dto.Bundle;
import jasper.domain.Ref;
import jasper.errors.ModifiedException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class IngestBundleTest {
	@Test
	void testConflictsOnlySuppressedForBackgroundScripts() {
		var ingest = new IngestBundle();
		ingest.ingestRef = mock(Ingest.class);
		var ref = new Ref();
		var bundle = new Bundle();
		bundle.setRef(new Ref[]{ref});
		var conflict = new ModifiedException("Ref");
		doThrow(conflict).when(ingest.ingestRef).update("", ref, true);

		assertThatThrownBy(() -> ingest.createOrUpdate(bundle, "", "tag:/webhook", true)).isSameAs(conflict);
		ingest.createOrUpdate(bundle, "", "tag:/background");
	}

	@Test
	void testWriteFailurePropagatesOnlyForHttpScripts() {
		var ingest = new IngestBundle();
		ingest.ingestRef = mock(Ingest.class);
		ingest.tagger = mock(Tagger.class);
		var ref = new Ref();
		ref.setUrl("https://example.com");
		var bundle = new Bundle();
		bundle.setRef(new Ref[]{ref});
		var failure = new DataAccessResourceFailureException("Database unavailable");
		doThrow(failure).when(ingest.ingestRef).update("", ref, true);

		assertThatThrownBy(() -> ingest.createOrUpdate(bundle, "", "tag:/webhook", true)).isSameAs(failure);
		verifyNoInteractions(ingest.tagger);

		ingest.createOrUpdate(bundle, "", "tag:/background");
		verify(ingest.tagger).attachError("tag:/background", "", "Error ingesting Ref " + ref.getUrl(), failure.getMessage());
	}
}
