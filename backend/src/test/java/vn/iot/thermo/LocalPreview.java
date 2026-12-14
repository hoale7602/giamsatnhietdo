package vn.iot.thermo;

import org.springframework.boot.builder.SpringApplicationBuilder;

/** Test-only preview: no production SQL connection and no real Firebase data. */
public class LocalPreview {
    public static void main(String[] args) throws InterruptedException {
        var context = new SpringApplicationBuilder(Application.class, SystemIntegrationTest.Stores.class)
            .profiles("test").run("--server.port=8081", "--server.address=127.0.0.1");
        var users = context.getBean(UserRepository.class);
        var admin = users.findByUsername("admin").orElseThrow();
        admin.mustChangePassword = false;
        users.save(admin); // Seed the existing-password state for UI QA only.
        Thread.currentThread().join();
    }
}
