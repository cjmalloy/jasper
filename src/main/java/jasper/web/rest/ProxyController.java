package jasper.web.rest;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import jasper.aop.ClearIdle;
import jasper.client.JasperClient;
import jasper.config.Props;
import jasper.domain.Ref;
import jasper.domain.proj.HasOrigin;
import jasper.errors.NotFoundException;
import jasper.service.ProxyService;
import jasper.service.dto.RefDto;
import org.hibernate.validator.constraints.Length;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import static jasper.domain.Ref.URL_LEN;
import static jasper.domain.proj.HasOrigin.ORIGIN_LEN;
import static org.apache.commons.io.FilenameUtils.getName;
import static org.apache.commons.lang3.StringUtils.isBlank;
import static org.apache.commons.lang3.StringUtils.isNotBlank;

@ClearIdle
@RestController
@RequestMapping("api/v1/proxy")
@Validated
@Tag(name = "Proxy")
@ApiResponses({
	@ApiResponse(responseCode = "500", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
	@ApiResponse(responseCode = "503", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
})
public class ProxyController {

	@Autowired
	Props props;

	@Autowired
	ProxyService proxyService;

	@Autowired
	JasperClient jasperClient;

	private static final String CONTENT_SECURITY_POLICY = "Content-Security-Policy";

	@ApiResponses({
		@ApiResponse(responseCode = "204"),
	})
	@GetMapping({"prefetch", "prefetch/{filename:.+}"})
	ResponseEntity<String> preFetch(
		@RequestParam @Length(max = URL_LEN) @Pattern(regexp = Ref.REGEX) String url,
		@RequestParam(defaultValue = "") @Length(max = ORIGIN_LEN) @Pattern(regexp = HasOrigin.REGEX) String origin,
		@RequestParam(defaultValue = "false") boolean thumbnail,
		@PathVariable(required = false) String filename
	) {
		proxyService.preFetch(url, origin, thumbnail);
		return ResponseEntity.noContent()
			.cacheControl(CacheControl.maxAge(100, TimeUnit.DAYS).cachePrivate())
			.build();
	}

	@ApiResponses({
		@ApiResponse(responseCode = "200"),
		@ApiResponse(responseCode = "206"),
		@ApiResponse(responseCode = "404"),
		@ApiResponse(responseCode = "416", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
	})
	@GetMapping({"", "{filename:.+}"})
	ResponseEntity<StreamingResponseBody> fetch(
		@RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader,
		@RequestParam @Length(max = URL_LEN) @Pattern(regexp = Ref.REGEX) String url,
		@RequestParam(defaultValue = "") @Length(max = ORIGIN_LEN) @Pattern(regexp = HasOrigin.REGEX) String origin,
		@RequestParam(defaultValue = "false") boolean thumbnail,
		@PathVariable(required = false) String filename,
		WebRequest request
	) throws IOException, URISyntaxException {
		var forward = isNotBlank(props.getCacheApi()) && !proxyService.hasFileCache() && proxyService.isCacheBacked(url, origin);
		var is = forward ? null : proxyService.fetch(url, origin, thumbnail);
		if (!forward && is == null) throw new NotFoundException(url);
		var ref = proxyService.stat(url, origin, thumbnail);
		// The cache server may have just generated a thumbnail that isn't in the local metadata.
		var cache = forward && thumbnail ? null : proxyService.cache(url, origin, thumbnail);
		if (isBlank(filename) || filename.equals(url)) filename = "file";
		try {
			filename
				= ref != null && isNotBlank(ref.getTitle()) ? ref.getTitle()
				: isNotBlank(getName(new URI(url).getPath())) ? getName(new URI(url).getPath())
				: filename;
		} catch (URISyntaxException ignored) { }
		var headers = new HttpHeaders();
		headers.set(CONTENT_SECURITY_POLICY, props.getSecurity().getContentSecurityPolicy());
		headers.set(HttpHeaders.CONTENT_DISPOSITION, "inline; filename*=UTF-8''" +
			URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20"));
		return forward
			? CacheResponse.forward(jasperClient, new URI(props.getCacheApi()), request, url, origin, thumbnail, cache, headers)
			: CacheResponse.local(is, cache, rangeHeader, headers);
	}

	@ApiResponses({
		@ApiResponse(responseCode = "201"),
	})
	@ResponseStatus(HttpStatus.CREATED)
	@PostMapping
	RefDto save(
		@RequestParam(required = false) String title,
		@RequestParam(required = false) String mime,
		@RequestParam(defaultValue = "") @Length(max = ORIGIN_LEN) @Pattern(regexp = HasOrigin.REGEX) String origin,
		InputStream data
	) throws IOException {
		return proxyService.save(origin, title, data, mime);
	}

	@ApiResponses({
		@ApiResponse(responseCode = "204"),
	})
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@DeleteMapping
	void clearDeleted(
		@RequestParam(defaultValue = "") @Length(max = ORIGIN_LEN) @Pattern(regexp = HasOrigin.REGEX) String origin
	) {
		proxyService.clearDeleted(origin);
	}
}
