package jasper.component.delta;

import jakarta.annotation.PostConstruct;
import jasper.component.Tagger;
import jasper.domain.Ref;
import jasper.repository.RefRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import static jasper.util.Logging.getMessage;

/**
 * Flag a Ref's metadata for regen by the backfill.
 */
@Profile("scripts")
@Component
public class DeltaRegen implements Async.AsyncRunner {
	private static final Logger logger = LoggerFactory.getLogger(DeltaRegen.class);
	public static final String TAG = "+plugin/delta/regen";

	@Autowired
	Async async;

	@Autowired
	Tagger tagger;

	@Autowired
	RefRepository refRepository;

	@PostConstruct
	void init() {
		async.addAsyncTag(TAG, this);
	}

	@Override
	public void run(Ref ref) {
		logger.info("{} Regen metadata {}", ref.getOrigin(), ref.getUrl());
		// Remove the tag first, so its metadata update does not clear the regen flag
		tagger.tag(ref.getUrl(), ref.getOrigin(), "-" + TAG);
		try {
			refRepository.regen(ref.getUrl(), ref.getOrigin());
		} catch (Exception e) {
			tagger.attachError(ref.getOrigin(), ref, "Error flagging metadata for regen", getMessage(e));
		}
	}
}
