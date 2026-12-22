package jasper.web.rest;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Pattern;
import jasper.aop.ClearIdle;
import jasper.component.ConfigCache;
import jasper.domain.proj.HasOrigin;
import jasper.errors.ScriptException;
import jasper.errors.UntrustedScriptException;
import jasper.security.Auth;
import jasper.service.FnService;
import org.hibernate.validator.constraints.Length;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static jasper.component.dto.LambdaRequest.request;
import static jasper.config.WebConfigurer.RAW_BODY;
import static jasper.component.dto.LambdaResponse.response;
import static jasper.domain.proj.HasOrigin.ORIGIN_LEN;
import static jasper.domain.proj.Tag.prefix;
import static org.springframework.web.bind.annotation.RequestMethod.DELETE;
import static org.springframework.web.bind.annotation.RequestMethod.GET;
import static org.springframework.web.bind.annotation.RequestMethod.PATCH;
import static org.springframework.web.bind.annotation.RequestMethod.POST;
import static org.springframework.web.bind.annotation.RequestMethod.PUT;

/**
 * Functions run the script in the fn/{tag} Template. Fixed endpoints under fn/ (scrape, oembed)
 * take precedence and cannot be overridden.
 */
@Profile("fn")
@ClearIdle
@RestController
@RequestMapping("api/v1/fn")
@Validated
@Tag(name = "Function")
public class FnController {

	@Autowired
	FnService fnService;

	@Autowired
	ConfigCache configs;

	@Autowired
	Auth auth;

	@ApiResponses({
		@ApiResponse(responseCode = "200"),
		@ApiResponse(responseCode = "204"),
		@ApiResponse(responseCode = "403", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
		@ApiResponse(responseCode = "500", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
	})
	@RequestMapping(path = "{*tag}", method = { GET, POST, PUT, PATCH, DELETE })
	ResponseEntity<byte[]> fn(
		@RequestAttribute(name = RAW_BODY, required = false) byte[] body,
		@PathVariable String tag,
		@RequestParam(required = false) @Length(max = ORIGIN_LEN) @Pattern(regexp = HasOrigin.REGEX) String origin,
		HttpServletRequest request
	) throws UntrustedScriptException, ScriptException {
		return response(fnService.run(configs.getFn(prefix("fn", tag), origin != null ? origin : auth.getOrigin()), request(request, body)));
	}
}
