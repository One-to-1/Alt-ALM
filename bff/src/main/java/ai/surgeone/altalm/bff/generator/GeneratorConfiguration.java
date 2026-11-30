package ai.surgeone.altalm.bff.generator;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Binds {@link GeneratorProperties}. The generator's beans are components in this package. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GeneratorProperties.class)
public class GeneratorConfiguration {
}
