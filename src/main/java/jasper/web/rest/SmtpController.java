package jasper.web.rest;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jasper.aop.ClearIdle;
import jasper.service.SmtpService;
import jasper.service.dto.SmtpWebhookDto;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Fixed smtp function. Only enabled by the _fn/smtp or fn/smtp Template.
 */
@ClearIdle
@RestController
@Validated
@Tag(name = "smtp")
@ApiResponses({
	@ApiResponse(responseCode = "204"),
	@ApiResponse(responseCode = "400", content = @Content()),
	@ApiResponse(responseCode = "403", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
	@ApiResponse(responseCode = "404", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
	@ApiResponse(responseCode = "409", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
})
public class SmtpController {

	@Autowired
	SmtpService smtpService;

	@PostMapping("api/v1/fn/smtp")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void smtpFn(@RequestBody SmtpWebhookDto email) {
		smtpService.create(email);
	}

	/**
	 * @deprecated Use the smtp function: POST /api/v1/fn/smtp
	 */
	@Deprecated
	@PostMapping("api/v1/webhook/smtp")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void smtp(@RequestBody SmtpWebhookDto email) {
		smtpFn(email);
	}
}
