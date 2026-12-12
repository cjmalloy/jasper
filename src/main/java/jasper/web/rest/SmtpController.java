package jasper.web.rest;

import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import jasper.aop.ClearIdle;
import jasper.domain.proj.HasOrigin;
import jasper.service.FnService;
import jasper.service.SmtpService;
import jasper.service.dto.SmtpWebhookDto;
import org.hibernate.validator.constraints.Length;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import static jasper.domain.proj.HasOrigin.ORIGIN_LEN;

/**
 * Fixed smtp webhook. Only enabled by the _webhook/smtp or webhook/smtp Template, and checks its
 * role (default ROLE_USER) instead of webhook auth.
 */
@ClearIdle
@RestController
@Validated
@Tag(name = "webhook")
@ApiResponses({
	@ApiResponse(responseCode = "204"),
	@ApiResponse(responseCode = "400", content = @Content()),
	@ApiResponse(responseCode = "403", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
	@ApiResponse(responseCode = "404", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
	@ApiResponse(responseCode = "409", content = @Content(schema = @Schema(ref = "https://opensource.zalando.com/problem/schema.yaml#/Problem"))),
})
public class SmtpController {

	@Autowired
	FnService fnService;

	@Autowired
	SmtpService smtpService;

	@PostMapping("pub/api/v1/webhook/smtp")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void smtpWebhook(
		@RequestParam(defaultValue = "") @Length(max = ORIGIN_LEN) @Pattern(regexp = HasOrigin.REGEX) String origin,
		@RequestBody SmtpWebhookDto email
	) {
		fnService.check("webhook", "smtp", origin);
		smtpService.create(email, origin);
	}

	/**
	 * @deprecated Use the smtp webhook: POST /pub/api/v1/webhook/smtp
	 */
	@Deprecated
	@PostMapping("api/v1/webhook/smtp")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void smtp(
		@RequestParam(defaultValue = "") @Length(max = ORIGIN_LEN) @Pattern(regexp = HasOrigin.REGEX) String origin,
		@RequestBody SmtpWebhookDto email
	) {
		smtpWebhook(origin, email);
	}
}
