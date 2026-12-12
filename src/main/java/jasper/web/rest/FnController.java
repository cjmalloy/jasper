package jasper.web.rest;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jasper.aop.ClearIdle;
import jasper.errors.ScriptException;
import jasper.errors.UntrustedScriptException;
import jasper.service.FnService;
import jasper.util.LambdaHttp;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.apache.commons.lang3.StringUtils.removeStart;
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

	@ApiResponses({
		@ApiResponse(responseCode = "200"),
		@ApiResponse(responseCode = "204"),
		@ApiResponse(responseCode = "403", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
		@ApiResponse(responseCode = "404", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
		@ApiResponse(responseCode = "500", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
	})
	@RequestMapping(path = "{*tag}", method = { GET, POST, PUT, PATCH, DELETE })
	ResponseEntity<byte[]> fn(
		@PathVariable String tag,
		@RequestBody(required = false) byte[] body,
		HttpServletRequest request
	) throws UntrustedScriptException, ScriptException {
		return LambdaHttp.response(fnService.run(removeStart(tag, "/"), LambdaHttp.request(request, body)));
	}
}
