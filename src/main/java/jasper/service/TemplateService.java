package jasper.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.fge.jsonpatch.JsonPatchException;
import com.github.fge.jsonpatch.Patch;
import io.micrometer.core.annotation.Timed;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import jasper.component.IngestTemplate;
import jasper.domain.Template;
import jasper.errors.InvalidPatchException;
import jasper.errors.NotFoundException;
import jasper.repository.TemplateRepository;
import jasper.repository.filter.TagFilter;
import jasper.security.Auth;
import jasper.service.dto.DtoMapper;
import jasper.service.dto.TemplateDto;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static jasper.component.Replicator.deletedTag;
import static jasper.component.Replicator.isDeletorTag;
import static jasper.domain.proj.Tag.localTag;
import static jasper.domain.proj.Tag.tagOrigin;
import static jasper.repository.spec.SortSpec.sortTags;
import static jasper.security.AuthoritiesConstants.MOD;
import static org.springframework.data.domain.PageRequest.of;

@Service
public class TemplateService {

	@Autowired
	TemplateRepository templateRepository;

	@Autowired
	IngestTemplate ingest;

	@Autowired
	Auth auth;

	@Value("#{environment.matchesProfiles('archive')}")
	boolean archive;

	@Autowired
	DtoMapper mapper;

	@Autowired
	ObjectMapper objectMapper;

	@Autowired
	Validator beanValidator;

	@PreAuthorize("@auth.canEditConfig(#template)")
	@Timed(value = "jasper.service", extraTags = {"service", "template"}, histogram = true)
	public Instant create(Template template) {
		ingest.create(template);
		return template.getModified();
	}

	@PreAuthorize("@auth.canEditConfig(#template)")
	@Timed(value = "jasper.service", extraTags = {"service", "template"}, histogram = true)
	public void push(Template template) {
		ingest.push(template);
	}

	@Transactional(readOnly = true)
	@PreAuthorize("@auth.canReadTag(#qualifiedTag)")
	@Cacheable(value = "template-dto-cache", key = "#qualifiedTag")
	@Timed(value = "jasper.service", extraTags = {"service", "template"}, histogram = true)
	public TemplateDto get(String qualifiedTag) {
		return templateRepository.findCurrent(qualifiedTag)
			.map(mapper::domainToDto)
			.orElseThrow(() -> new NotFoundException("Template " + qualifiedTag));
	}

	@Transactional(readOnly = true)
	@PreAuthorize("@auth.canReadOrigin(#origin)")
	@Timed(value = "jasper.service", extraTags = {"service", "template"}, histogram = true)
	public Instant cursor(String origin) {
		return templateRepository.getCursor(origin);
	}

	@Transactional(readOnly = true)
	@PreAuthorize("@auth.minRole()")
	@Cacheable(value = "template-dto-page-cache", key = "#filter.cacheKey(#pageable)", condition = "@auth.hasRole('MOD')")
	@Timed(value = "jasper.service", extraTags = {"service", "template"}, histogram = true)
	public Page<TemplateDto> page(TagFilter filter, Pageable pageable) {
		return templateRepository.findAll(
			sortTags(
				auth.<Template>tagReadSpec()
					.and(filter.spec("config", "defaults", "schema")),
				pageable, "config", "defaults", "schema"),
			of(pageable.getPageNumber(), pageable.getPageSize()))
			.map(mapper::domainToDto);
	}

	@PreAuthorize("@auth.canEditConfig(#template)")
	@Timed(value = "jasper.service", extraTags = {"service", "template"}, histogram = true)
	public Instant update(Template template) {
		ingest.update(template);
		return template.getModified();
	}

	@PreAuthorize("@auth.canEditConfig(#qualifiedTag)")
	@Timed(value = "jasper.service", extraTags = {"service", "template"}, histogram = true)
	public Instant patch(String qualifiedTag, Instant cursor, Patch patch) {
		var created = false;
		var template = templateRepository.findCurrent(qualifiedTag).orElse(null);
		if (template == null) {
			created = true;
			template = new Template();
			template.setTag(localTag(qualifiedTag));
			template.setOrigin(tagOrigin(qualifiedTag));
		}
		try {
			var patched = patch.apply(objectMapper.convertValue(template, JsonNode.class));
			var updated = objectMapper.treeToValue(patched, Template.class);
			if (!localTag(qualifiedTag).equals(updated.getTag()) || !tagOrigin(qualifiedTag).equals(updated.getOrigin())) throw new InvalidPatchException("Template " + qualifiedTag);
			// PATCH bodies skip the controller @Valid, so validate the patched result
			var violations = beanValidator.validate(updated);
			if (!violations.isEmpty()) throw new ConstraintViolationException(violations);
			if (created) {
				return create(updated);
			} else {
				updated.setModified(cursor);
				return update(updated);
			}
		} catch (JsonPatchException | JsonProcessingException e) {
			throw new InvalidPatchException("Template " + qualifiedTag, e);
		}
	}

	@PreAuthorize("@auth.canEditConfig(#qualifiedTag) or @auth.subOrigin(#qualifiedTag) and @auth.hasRole('MOD')")
	@Timed(value = "jasper.service", extraTags = {"service", "template"}, histogram = true)
	public void delete(String qualifiedTag) {
		if (archive && isDeletorTag(qualifiedTag)) {
			// In archive mode deleting a deletor tag prunes the tag it deletes
			var parent = deletedTag(qualifiedTag);
			if (!auth.canEditConfig(parent) && !(auth.subOrigin(parent) && auth.hasRole(MOD))) throw new AccessDeniedException("Cannot delete " + parent);
		}
		try {
			ingest.delete(qualifiedTag);
		} catch (EmptyResultDataAccessException e) {
			// Delete is idempotent
		}
	}
}
