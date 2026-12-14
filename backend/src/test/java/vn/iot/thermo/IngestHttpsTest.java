package vn.iot.thermo;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.time.Duration;
import java.util.Base64;
import javax.net.ssl.*;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.assertThat;

class IngestHttpsTest {
    @Test void additionalConnectorAcceptsAValidatedTlsClient(@TempDir Path dir) throws Exception {
        // Test-only identity and loopback listener. No broker, SQL or production keys.
        Path store = dir.resolve("identity.p12");
        String keytool = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        var generate = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin",keytool).toString(),
            "-genkeypair","-alias","test","-keyalg","RSA","-keystore",store.toString(),"-storepass","test-only",
            "-dname","CN=localhost","-ext","SAN=IP:127.0.0.1","-validity","1","-storetype","PKCS12").start();
        assertThat(generate.waitFor()).isZero();
        var keys = KeyStore.getInstance(store.toFile(),"test-only".toCharArray());
        var cert = dir.resolve("test.crt");
        var key = dir.resolve("test.key");
        Files.writeString(cert,pem("CERTIFICATE",keys.getCertificate("test").getEncoded()));
        Files.writeString(key,pem("PRIVATE KEY",keys.getKey("test","test-only".toCharArray()).getEncoded()));
        var tomcat = new Tomcat();
        tomcat.setBaseDir(dir.resolve("server").toString());
        var connector = IngestHttps.connector(0,cert,key);
        connector.setProperty("address","127.0.0.1");
        tomcat.setConnector(connector);
        var context = tomcat.addContext("",dir.toString());
        Tomcat.addServlet(context,"time",new jakarta.servlet.http.HttpServlet() {
            protected void doGet(jakarta.servlet.http.HttpServletRequest req,jakarta.servlet.http.HttpServletResponse res)
                throws java.io.IOException { res.getWriter().print(req.isSecure()); }
        });
        context.addServletMappingDecoded("/api/ingest/clock","time");
        try {
            tomcat.start();
            var trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(keys);
            var tls=SSLContext.getInstance("TLS");
            tls.init(null,trust.getTrustManagers(),null);
            try (var http=HttpClient.newBuilder().sslContext(tls).build()) {
                var url=URI.create("https://127.0.0.1:"+connector.getLocalPort()+"/api/ingest/clock");
                var response=http.send(HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(8)).build(),
                    HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(response.body()).isEqualTo("true");
            }
        } finally { tomcat.stop(); tomcat.destroy(); }
    }
    private static String pem(String label, byte[] data) {
        return "-----BEGIN "+label+"-----\n"+Base64.getMimeEncoder().encodeToString(data)+"\n-----END "+label+"-----\n";
    }
}
