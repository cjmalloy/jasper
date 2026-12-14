package jasper.component.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * Output of function and webhook scripts: a Bundle to ingest and an optional HTTP response.
 */
@Getter
@Setter
public class LambdaBundle extends Bundle {
	private LambdaResponse response;
}
