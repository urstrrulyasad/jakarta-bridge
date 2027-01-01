package io.github.urstrrulyasad.jakartabridge.it;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnClass(name = {"javax.servlet.ServletRequest", "javax.sql.DataSource"})
public class LegacyAutoConfiguration {
    @Bean public String bridgeConditionMarker() { return "activated"; }
}
