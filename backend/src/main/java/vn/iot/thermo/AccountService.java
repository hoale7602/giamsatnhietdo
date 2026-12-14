package vn.iot.thermo;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService implements ApplicationRunner {
    private final UserRepository users;
    private final GrantRepository grants;
    private final DeviceRepository devices;
    private final PasswordEncoder passwords;
    private final String initialPassword;
    public AccountService(UserRepository users, GrantRepository grants, DeviceRepository devices,
        PasswordEncoder passwords, @Value("${app.admin-password:}") String initialPassword) {
        this.users = users; this.grants = grants; this.devices = devices; this.passwords = passwords; this.initialPassword = initialPassword;
    }
    @Override @Transactional
    public void run(ApplicationArguments args) {
        if (users.findByUsername("admin").isEmpty()) {
            validatePassword(initialPassword);
            UserAccount admin = new UserAccount(); admin.username = "admin"; admin.role = "ADMIN";
            admin.passwordHash = passwords.encode(initialPassword); users.save(admin);
        }
    }
    public UserAccount current(Authentication auth) {
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getName())) throw ApiException.unauthorized();
        UserAccount user = users.findByUsername(auth.getName()).orElseThrow(ApiException::unauthorized);
        if (!user.enabled) throw ApiException.unauthorized();
        return user;
    }
    public Dtos.UserView view(UserAccount u) {
        return new Dtos.UserView(u.id, u.username, u.role, u.enabled, u.mustChangePassword,
            grants.findByUserId(u.id).stream().map(g -> g.deviceId).toList());
    }
    public boolean canView(UserAccount user, String deviceId) {
        return user.enabled && !user.mustChangePassword && ("ADMIN".equals(user.role) || grants.existsByUserIdAndDeviceId(user.id, deviceId));
    }
    public void requireView(UserAccount user, String deviceId) { if (!canView(user, deviceId)) throw ApiException.forbidden(); }
    @Transactional
    public Dtos.UserView create(Dtos.CreateUser request) {
        String username = request.username().toLowerCase(Locale.ROOT);
        if (users.findByUsername(username).isPresent()) throw new ApiException(org.springframework.http.HttpStatus.CONFLICT, "Tên đăng nhập đã tồn tại.");
        validatePassword(request.password());
        UserAccount user = new UserAccount(); user.username = username; user.passwordHash = passwords.encode(request.password());
        return view(users.save(user));
    }
    @Transactional
    public void changePassword(UserAccount user, Dtos.ChangePassword request) {
        if (!passwords.matches(request.currentPassword(), user.passwordHash)) throw ApiException.badRequest("Mật khẩu hiện tại không đúng.");
        validatePassword(request.newPassword());
        if (passwords.matches(request.newPassword(), user.passwordHash)) throw ApiException.badRequest("Mật khẩu mới phải khác mật khẩu hiện tại.");
        user.passwordHash = passwords.encode(request.newPassword()); user.mustChangePassword = false; users.save(user);
    }
    @Transactional
    public void reset(String id, String password) {
        UserAccount user = users.findById(id).orElseThrow(ApiException::notFound);
        if ("ADMIN".equals(user.role)) throw ApiException.badRequest("Dùng trang đổi mật khẩu cho tài khoản admin.");
        validatePassword(password); user.passwordHash = passwords.encode(password); user.mustChangePassword = true; users.save(user);
    }
    @Transactional
    public void enabled(String id, boolean enabled) {
        UserAccount user = users.findById(id).orElseThrow(ApiException::notFound);
        if ("ADMIN".equals(user.role)) throw ApiException.badRequest("Không thể khóa tài khoản quản trị mặc định.");
        user.enabled = enabled; users.save(user);
    }
    @Transactional
    public void assign(String id, List<String> deviceIds) {
        UserAccount user = users.findById(id).orElseThrow(ApiException::notFound);
        if ("ADMIN".equals(user.role)) throw ApiException.badRequest("Admin đã có quyền xem tất cả thiết bị.");
        Set<String> ids = new HashSet<>(deviceIds);
        if (devices.findAllById(ids).size() != ids.size()) throw ApiException.badRequest("Danh sách chứa thiết bị không tồn tại.");
        grants.deleteByUserId(id); grants.flush();
        grants.saveAll(ids.stream().map(deviceId -> new DeviceGrant(id, deviceId)).toList());
    }
    static void validatePassword(String password) {
        if (password == null || password.length() < 12 || password.getBytes(StandardCharsets.UTF_8).length > 72)
            throw ApiException.badRequest("Mật khẩu cần ít nhất 12 ký tự và tối đa 72 byte UTF-8. Thiết lập ADMIN_PASSWORD khi khởi tạo.");
    }
}
