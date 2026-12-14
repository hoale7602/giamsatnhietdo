package vn.iot.thermo;

import java.nio.file.Path;
import org.apache.catalina.connector.Connector;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.ingest.https-port")
class IngestHttps {
    @Bean WebServerFactoryCustomizer<TomcatServletWebServerFactory> ingestTls(
        @Value("${app.ingest.https-port}") int port,
        @Value("${app.ingest.certificate:./secrets/mqtt/server.crt}") String cert,
        @Value("${app.ingest.private-key:./secrets/mqtt/server.key}") String key) {
        return factory -> factory.addAdditionalTomcatConnectors(connector(port, Path.of(cert), Path.of(key)));
    }

    static Connector connector(int port, Path cert, Path key) {
        var tls = new SSLHostConfig();
        tls.setProtocols("TLSv1.2,+TLSv1.3");
        var identity = new SSLHostConfigCertificate(tls, SSLHostConfigCertificate.Type.UNDEFINED);
        identity.setCertificateFile(cert.toAbsolutePath().toString());
        identity.setCertificateKeyFile(key.toAbsolutePath().toString());
        tls.addCertificate(identity);
        var connector = new Connector("org.apache.coyote.http11.Http11NioProtocol");
        connector.setPort(port);
        connector.setScheme("https");
        connector.setSecure(true);
        connector.setProperty("SSLEnabled", "true");
        connector.addSslHostConfig(tls);
        return connector;
    }
}
