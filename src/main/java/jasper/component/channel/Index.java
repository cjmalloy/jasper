package jasper.component.channel;

import jasper.component.ConfigCache;
import jasper.repository.IndexRepository;
import jasper.service.dto.TemplateDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.integration.annotation.ServiceActivator;
import org.springframework.messaging.Message;
import org.springframework.stereotype.Component;

import static jasper.domain.proj.HasOrigin.origin;
import static org.apache.commons.lang3.StringUtils.isBlank;

@Component
public class Index {
	private static final Logger logger = LoggerFactory.getLogger(Index.class);

	@Autowired
	IndexRepository indexRepository;

	@Autowired
	ConfigCache configs;

	@ServiceActivator(inputChannel = "templateRxChannel")
	public void handleTemplateUpdate(Message<TemplateDto> message) {
		if (!configs.root().script("_config/index", "")) return;
		if (isBlank(origin(message.getHeaders().get("origin").toString())) && "_config/index".equals(message.getPayload().getTag())) {
			updateIndex();
		}
	}

	@EventListener(ApplicationReadyEvent.class)
	public void init() {
		try {
			indexRepository.loadFulltextLanguage();
		} catch (Exception e) {
			logger.error("Error reading full text search language", e);
		}
		if (!configs.root().script("_config/index", "")) return;
		updateIndex();
	}

	public void updateIndex() {
		logger.info("Updating DB indices");
		var index = configs.index();
		if (index.isTags()) {
			try {
				indexRepository.buildTags();
			} catch (Exception ignored) {}
			try {
				indexRepository.buildExpandedTags();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropTags();
			indexRepository.dropExpandedTags();
		}
		if (index.isSources()) {
			try {
				indexRepository.buildSources();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropSources();
		}
		if (index.isAlts()) {
			try {
				indexRepository.buildAlts();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropAlts();
		}
		if (index.isResponses()) {
			try {
				indexRepository.buildResponses();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropResponses();
		}
		if (index.isInternalResponses()) {
			try {
				indexRepository.buildInternalResponses();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropInternalResponses();
		}
		if (index.isFulltext()) {
			try {
				indexRepository.buildFulltext(index.getFulltextLanguage());
			} catch (Exception e) {
				logger.error("Error building full text index in {}, searches keep the previous language", index.getFulltextLanguage(), e);
			}
		} else {
			indexRepository.dropFulltext();
		}
		if (index.isFuzzy()) {
			try {
				indexRepository.buildFuzzy();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropFuzzy();
		}
		if (index.isPublished()) {
			try {
				indexRepository.buildPublished();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropPublished();
		}
		if (index.isModified()) {
			try {
				indexRepository.buildModified();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropModified();
		}
		if (index.isCreated()) {
			try {
				indexRepository.buildCreated();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropCreated();
		}
		if (index.isTitle()) {
			try {
				indexRepository.buildTitle();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropTitle();
		}
		if (index.isOrigin()) {
			try {
				indexRepository.buildOrigin();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropOrigin();
		}
		if (index.isNewResponse()) {
			try {
				indexRepository.buildNewResponse();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropNewResponse();
		}
		if (index.isNewReaction()) {
			try {
				indexRepository.buildNewReaction();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropNewReaction();
		}
		if (index.isIgnored()) {
			try {
				indexRepository.buildIgnored();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropIgnored();
		}
		if (index.isCascade()) {
			try {
				indexRepository.buildCascade();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropCascade();
		}
		if (index.isRegen()) {
			try {
				indexRepository.buildRegen();
			} catch (Exception ignored) {}
		} else {
			indexRepository.dropRegen();
		}
		try {
			indexRepository.updateHotTags(index.getHotTags());
		} catch (Exception e) {
			logger.error("Error updating hot tag indices", e);
		}
		try {
			indexRepository.updateHotPlugins(index.getHotPlugins());
		} catch (Exception e) {
			logger.error("Error updating hot plugin indices", e);
		}
		try {
			indexRepository.updateHotResponses(index.getHotResponses());
		} catch (Exception e) {
			logger.error("Error updating hot response indices", e);
		}
		try {
			indexRepository.updateHotRemoteResponses(index.getHotRemoteResponses());
		} catch (Exception e) {
			logger.error("Error updating hot remote response indices", e);
		}
	}

}
