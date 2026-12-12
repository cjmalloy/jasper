package jasper.web.rest;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Pattern;
import jasper.aop.ClearIdle;
import jasper.domain.proj.HasOrigin;
import jasper.errors.ScriptException;
import jasper.errors.UntrustedScriptException;
import jasper.service.SmtpService;
import jasper.service.WebhookService;
import jasper.service.dto.SmtpWebhookDto;
import jasper.web.LambdaHttp;
import org.hibernate.validator.constraints.Length;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import static jasper.domain.proj.HasOrigin.ORIGIN_LEN;
import static org.apache.commons.lang3.StringUtils.removeStart;
import static org.springframework.web.bind.annotation.RequestMethod.DELETE;
import static org.springframework.web.bind.annotation.RequestMethod.GET;
import static org.springframework.web.bind.annotation.RequestMethod.PATCH;
import static org.springframework.web.bind.annotation.RequestMethod.POST;
import static org.springframework.web.bind.annotation.RequestMethod.PUT;

/**
 * Webhooks run the script in the webhook/{tag} Template. They have no CSRF protection or user,
 * so the Template authenticates the request.
 */
@Profile("webhook")
@ClearIdle
@RestController
@Validated
@Tag(name = "webhook")
public class WebhookController {
	private static final Logger logger = LoggerFactory.getLogger(WebhookController.class);

	@Autowired
	SmtpService smtpService;

	@Autowired
	WebhookService webhookService;

	@ApiResponses({
		@ApiResponse(responseCode = "200"),
		@ApiResponse(responseCode = "204"),
		@ApiResponse(responseCode = "400", content = @Content()),
		@ApiResponse(responseCode = "403", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
		@ApiResponse(responseCode = "404", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
		@ApiResponse(responseCode = "500", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
	})
	@RequestMapping(path = "pub/api/v1/webhook/{*tag}", method = { GET, POST, PUT, PATCH, DELETE })
	ResponseEntity<byte[]> webhook(
		// Read the raw body before @RequestParam parses form bodies
		@RequestBody(required = false) byte[] body,
		@PathVariable String tag,
		@RequestParam(defaultValue = "") @Length(max = ORIGIN_LEN) @Pattern(regexp = HasOrigin.REGEX) String origin,
		HttpServletRequest request
	) throws UntrustedScriptException, ScriptException {
		return LambdaHttp.response(webhookService.run(origin, removeStart(tag, "/"), LambdaHttp.request(request, body), body));
	}

	/**
	 * @deprecated Use the smtp webhook: POST /pub/api/v1/webhook/smtp
	 */
	@Deprecated
	@ApiResponses({
		@ApiResponse(responseCode = "204"),
		@ApiResponse(responseCode = "400", content = @Content()),
		@ApiResponse(responseCode = "403", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
		@ApiResponse(responseCode = "409", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
	})
	@PostMapping("api/v1/webhook/smtp")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void smtp(
		@RequestParam(defaultValue = "") @Length(max = ORIGIN_LEN) @Pattern(regexp = HasOrigin.REGEX) String origin,
		@RequestBody SmtpWebhookDto email
	) {
		webhookService.check(origin, "smtp");
		smtpService.create(email, origin);
	}
}
