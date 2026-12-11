package org.las.sso.reference.revocation;

import java.net.URI;
import java.time.Clock;
import java.util.Set;
import javax.sql.DataSource;
import org.las.sso.client.LasSsoClientProperties;
import org.las.sso.client.LasSsoIndependentSession;
import org.las.sso.client.resource.LasSsoResourceCredentials;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.oidc.OidcScopes;

@Configuration(proxyBeanMethods = false)
@Profile("c2-resource & !revocation-maintenance")
@EnableConfigurationProperties(ReferenceResourceConfiguration.Properties.class)
class ReferenceResourceConfiguration {
    @ConfigurationProperties("reference.resource")
    record Properties(
            @DefaultValue("urn:las:c2-resource") String audience,
            URI callbackUri,
            String keyBase64,
            boolean allowLoopbackHttp) {
        Properties {
            if (callbackUri == null
                    || callbackUri.getPath() == null
                    || !callbackUri.getPath().endsWith(LasSsoResourceCredentials.CALLBACK_PATH)
                    || keyBase64 == null
                    || keyBase64.isBlank()) {
                throw new IllegalArgumentException(
                        "Explicit resource callback URI and encryption key required");
            }
        }

        @Override
        public String toString() {
            return "Reference resource configuration [redacted]";
        }
    }

    @Bean
    @DependsOn("referenceRevocationStore")
    JdbcResourceCustody referenceResourceCustody(
            @Qualifier("referenceRevocationDataSource") DataSource dataSource,
            JdbcRevocationQueue queue,
            ClientRegistrationRepository registrations,
            Properties properties) {
        return new JdbcResourceCustody(
                dataSource, queue, registrations, new ResourceTokenCipher(properties.keyBase64()));
    }

    @Bean
    LasSsoResourceCredentials referenceResourceCredentials(
            LasSsoIndependentSession sessions,
            JdbcResourceCustody custody,
            ClientRegistrationRepository registrations,
            LasSsoClientProperties application,
            Properties properties) {
        var registration = registrations.findByRegistrationId(application.registrationId());
        return new LasSsoResourceCredentials(
                registration,
                properties.audience(),
                Set.of(OidcScopes.OPENID, OidcScopes.PROFILE),
                properties.callbackUri(),
                sessions,
                custody,
                Clock.systemUTC(),
                properties.allowLoopbackHttp());
    }

    @Bean
    ResourceReaper referenceResourceReaper(JdbcResourceCustody custody) {
        return new ResourceReaper(custody);
    }

    record ResourceReaper(JdbcResourceCustody custody) {
        @Scheduled(initialDelayString = "PT5S", fixedDelayString = "PT5S")
        void run() {
            custody.reap(Clock.systemUTC().instant());
        }
    }
}
