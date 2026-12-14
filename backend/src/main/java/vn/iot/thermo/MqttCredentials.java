package vn.iot.thermo;

import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
class MqttCredentials {
    record Issued(String deviceId, String host, int port, String password) {
        @Override public String toString() { return "Issued MQTT credentials for " + deviceId; }
    }

    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(MqttCredentials.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int ITERATIONS = 20_000;
    private static final String INSTALL = "set -eu; umask 077; f=$(mktemp /credentials/passwords.XXXXXX); "
        + "trap 'rm -f \"$f\"' EXIT; cat > \"$f\"; test -s \"$f\"; "
        + "chown 1883:1883 \"$f\"; chmod 640 \"$f\"; mv -f \"$f\" /credentials/passwords";

    private final DeviceRepository devices;
    private final ObjectProvider<MqttTelemetry> telemetry;
    private final Path passwordFile;
    private final String docker;
    private final String broker;
    private final String credentialVolume;
    private final URI address;

    MqttCredentials(DeviceRepository devices, ObjectProvider<MqttTelemetry> telemetry,
                    @Value("${app.mqtt.password-file}") String passwordFile,
                    @Value("${app.mqtt.docker-cli}") String docker,
                    @Value("${app.mqtt.broker-container}") String broker,
                    @Value("${app.mqtt.credential-volume}") String credentialVolume,
                    @Value("${app.mqtt.uri}") String uri) {
        this.devices = devices;
        this.telemetry = telemetry;
        this.passwordFile = Path.of(passwordFile).toAbsolutePath();
        Path desktopCli = Path.of("C:/Program Files/Docker/Docker/resources/bin/docker.exe");
        this.docker = "docker".equals(docker) && Files.isRegularFile(desktopCli) ? desktopCli.toString() : docker;
        this.broker = broker;
        this.credentialVolume = credentialVolume;
        this.address = URI.create(uri);
    }

    Issued issue(String requestedId) {
        var device = devices.findById(requestedId).orElseThrow(ApiException::notFound);
        requireApproved(device);
        var mqtt = telemetry.getIfAvailable();
        if (mqtt == null || !Files.isRegularFile(passwordFile))
            throw unavailable("Máy chủ chưa có cấu hình cấp mật khẩu MQTT.");

        Path lockFile = passwordFile.resolveSibling(".passwords.lock");
        try (var channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.tryLock()) {
            if (lock == null) throw busy();
            requireApproved(devices.findById(device.id).orElseThrow(ApiException::notFound));
            byte[] previous = Files.readAllBytes(passwordFile);
            String password = Secrets.randomHex(24);
            byte[] updated = replaceEntry(previous, device.id, hash(password));
            try {
                savePasswordFile(updated);
                install(updated);
                mqtt.verifyCredential(device.id, password);
                requireApproved(devices.findById(device.id).orElseThrow(ApiException::notFound));
            } catch (Exception failure) {
                rollback(previous, device.id);
                if (failure instanceof ApiException api) throw api;
                throw failure;
            }
            return new Issued(device.id, address.getHost(), address.getPort() < 0 ? 8883 : address.getPort(), password);
        } catch (OverlappingFileLockException e) {
            throw busy();
        } catch (Exception e) {
            if (e instanceof ApiException api) throw api;
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            LOG.warn("Could not issue an MQTT credential for {} ({})", device.id, e.getClass().getSimpleName());
            throw unavailable("Không xác nhận được mật khẩu với broker MQTT. Vui lòng thử lại.");
        }
    }

    static byte[] replaceEntry(byte[] source, String id, String hash) {
        StringBuilder result = new StringBuilder();
        new String(source, StandardCharsets.UTF_8).lines()
            .filter(line -> !line.startsWith(id + ":")).forEach(line -> result.append(line).append('\n'));
        return result.append(id).append(':').append(hash).append('\n').toString().getBytes(StandardCharsets.UTF_8);
    }

    static String hash(String password) throws GeneralSecurityException {
        byte[] salt = new byte[12];
        RANDOM.nextBytes(salt);
        var spec = new PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 512);
        try {
            var digest = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).getEncoded();
            var base64 = Base64.getEncoder();
            return "$7$" + ITERATIONS + "$" + base64.encodeToString(salt) + "$" + base64.encodeToString(digest);
        } finally {
            spec.clearPassword();
        }
    }

    private void install(byte[] hashes) throws IOException, InterruptedException {
        run(hashes, "run", "--rm", "--pull", "never", "-i", "--network", "none", "--user", "0:0",
            "--mount", "type=volume,source=" + credentialVolume + ",target=/credentials",
            "--entrypoint", "sh", "eclipse-mosquitto:2", "-c", INSTALL);
        run(new byte[0], "kill", "--signal", "HUP", broker);
    }

    private void run(byte[] input, String... arguments) throws IOException, InterruptedException {
        var command = new java.util.ArrayList<String>();
        command.add(docker);
        command.addAll(java.util.List.of(arguments));
        var process = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            try (var stdin = process.getOutputStream()) { stdin.write(input); }
            if (!process.waitFor(10, TimeUnit.SECONDS) || process.exitValue() != 0)
                throw new IOException("Broker credential update failed");
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private void savePasswordFile(byte[] hashes) throws IOException {
        Path temporary = Files.createTempFile(passwordFile.getParent(), ".passwords-", ".tmp");
        try {
            Files.write(temporary, hashes);
            Files.move(temporary, passwordFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private void rollback(byte[] previous, String deviceId) {
        try { savePasswordFile(previous); install(previous); }
        catch (Exception e) {
            LOG.error("Could not restore the broker password file after failed issue for {}", deviceId);
        }
    }

    private static void requireApproved(Device device) {
        if (!"APPROVED".equals(device.status)) throw ApiException.badRequest("Chỉ cấp mật khẩu MQTT cho thiết bị đã duyệt.");
    }

    private static ApiException busy() {
        return new ApiException(HttpStatus.CONFLICT, "Đang cấp mật khẩu MQTT. Vui lòng thử lại sau ít giây.");
    }

    private static ApiException unavailable(String message) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, message);
    }
}
