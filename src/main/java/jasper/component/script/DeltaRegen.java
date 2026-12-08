package jasper.component.script;

import jasper.component.Tagger;
import jasper.domain.Ref;
import jasper.repository.RefRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import static jasper.util.Logging.getMessage;

@Component
public class DeltaRegen {
	private static final Logger logger = LoggerFactory.getLogger(DeltaRegen.class);

	@Autowired
	Tagger tagger;

	@Autowired
	RefRepository refRepository;

	public void runScript(Ref ref) {
		logger.info("{} Regen metadata {}", ref.getOrigin(), ref.getUrl());
		// Remove the tag first, so its metadata update does not clear the regen flag
		tagger.tag(ref.getUrl(), ref.getOrigin(), "-_plugin/delta/regen");
		try {
			refRepository.regen(ref.getUrl(), ref.getOrigin());
		} catch (Exception e) {
			tagger.attachError(ref.getOrigin(), ref, "Error flagging metadata for regen", getMessage(e));
		}
	}
}
