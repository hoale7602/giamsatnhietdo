package vn.iot.thermo;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class MqttCredentialsTest {
    @Test void replacesOnlyTheSelectedAccountAndWritesMosquittoPbkdf2() throws Exception {
        var hash = MqttCredentials.hash("example-password");
        String[] fields = hash.split("\\$");
        assertThat(fields[1]).isEqualTo("7");
        var spec = new PBEKeySpec("example-password".toCharArray(), Base64.getDecoder().decode(fields[3]),
            Integer.parseInt(fields[2]), 512);
        try {
            assertThat(Base64.getDecoder().decode(fields[4]))
                .isEqualTo(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).getEncoded());
        } finally {
            spec.clearPassword();
        }
        var original = "thermolink-backend:existing\nesp:old\nesp-other:other\nesp:duplicate\n";
        assertThat(new String(MqttCredentials.replaceEntry(original.getBytes(StandardCharsets.UTF_8), "esp", hash),
            StandardCharsets.UTF_8)).isEqualTo("thermolink-backend:existing\nesp-other:other\nesp:" + hash + "\n");
    }
}
