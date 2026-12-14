package vn.iot.thermo;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.*;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.csrf.*;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration @EnableMethodSecurity
public class SecurityConfig {
    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(12); }
    @Bean UserDetailsService userDetailsService(UserRepository users) {
        return username -> users.findByUsername(username.toLowerCase(Locale.ROOT))
            .map(u -> User.withUsername(u.username).password(u.passwordHash).roles(u.role).disabled(!u.enabled).build())
            .orElseThrow(() -> new UsernameNotFoundException("Invalid credentials"));
    }
    @Bean SecurityFilterChain security(HttpSecurity http, UserRepository users, ObjectMapper json, AttemptLimiter limiter) throws Exception {
        var tokenRepository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        http.csrf(c -> c.csrfTokenRepository(tokenRepository).csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                .ignoringRequestMatchers("/api/ingest/**"))
            .authorizeHttpRequests(a -> a.requestMatchers("/api/auth/login", "/api/csrf", "/api/ingest/**", "/error").permitAll()
                .requestMatchers("/api/admin/**").hasRole("ADMIN")
                .requestMatchers("/api/**", "/ws/**").authenticated().anyRequest().permitAll())
            .formLogin(f -> f.loginProcessingUrl("/api/auth/login")
                .successHandler((request, response, authentication) -> write(response, json, 200, Map.of("authenticated", true)))
                .failureHandler((request, response, e) -> write(response, json, 401, Map.of("message", "Tên đăng nhập hoặc mật khẩu không đúng."))))
            .logout(l -> l.logoutUrl("/api/auth/logout").deleteCookies("SESSION")
                .logoutSuccessHandler((request, response, auth) -> response.setStatus(204)))
            .exceptionHandling(e -> e.authenticationEntryPoint((request, response, ex) -> write(response, json, 401, Map.of("message", "Vui lòng đăng nhập.")))
                .accessDeniedHandler((request, response, ex) -> write(response, json, 403, Map.of("message", "Không có quyền truy cập hoặc phiên CSRF đã hết hạn."))))
            .addFilterAfter(new AccountStateFilter(users, json), AnonymousAuthenticationFilter.class)
            .addFilterBefore(new OncePerRequestFilter() {
                @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
                    String path = request.getRequestURI();
                    if ("POST".equals(request.getMethod()) && (path.equals("/api/auth/login") || path.equals("/api/ingest/registrations"))
                        && !limiter.allow(path + ":" + request.getRemoteAddr())) {
                        response.setHeader("Retry-After", "60"); write(response, json, 429, Map.of("message", "Quá nhiều lần thử. Vui lòng chờ một phút.")); return;
                    }
                    chain.doFilter(request, response);
                }
            }, org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
    static void write(HttpServletResponse response, ObjectMapper json, int status, Object value) throws IOException {
        response.setStatus(status); response.setContentType("application/json;charset=UTF-8"); json.writeValue(response.getOutputStream(), value);
    }
    static class AccountStateFilter extends OncePerRequestFilter {
        private final UserRepository users;
        private final ObjectMapper json;
        AccountStateFilter(UserRepository users, ObjectMapper json) { this.users = users; this.json = json; }
        @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
            String path = request.getRequestURI();
            var auth = SecurityContextHolder.getContext().getAuthentication();
            if ((path.startsWith("/api/") || path.startsWith("/ws/")) && auth != null && !"anonymousUser".equals(auth.getName())) {
                var user = users.findByUsername(auth.getName());
                if (user.isEmpty() || !user.get().enabled) {
                    if (request.getSession(false) != null) request.getSession(false).invalidate();
                    SecurityContextHolder.clearContext(); write(response, json, 401, Map.of("message", "Tài khoản đã bị khóa.")); return;
                }
                if (user.get().mustChangePassword && !path.equals("/api/auth/me") && !path.equals("/api/auth/password")
                    && !path.equals("/api/auth/logout") && !path.equals("/api/csrf")) {
                    write(response, json, 403, Map.of("message", "Bạn cần đổi mật khẩu trước khi tiếp tục.", "code", "PASSWORD_CHANGE_REQUIRED")); return;
                }
            }
            chain.doFilter(request, response);
        }
    }
}
