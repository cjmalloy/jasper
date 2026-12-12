package jasper.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jasper.component.ConfigCache;
import jasper.security.Auth;
import jasper.web.FnInterceptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class FnConfiguration implements WebMvcConfigurer {

	@Autowired
	ConfigCache configs;

	@Autowired
	Auth auth;

	@Autowired
	ObjectMapper objectMapper;

	@Override
	public void addInterceptors(InterceptorRegistry registry) {
		registry.addInterceptor(new FnInterceptor(configs, auth, objectMapper))
			.addPathPatterns(FnInterceptor.PATHS);
	}
}
