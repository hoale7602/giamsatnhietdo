package vn.iot.thermo;

import java.util.Map;
import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

public class ApiException extends RuntimeException {
    public final HttpStatus status;
    final String reason;
    public ApiException(HttpStatus status, String message) { this(status, message, null); }
    ApiException(HttpStatus status, String message, String reason) {
        super(message); this.status = status; this.reason = reason;
    }
    public static ApiException unauthorized() { return new ApiException(HttpStatus.UNAUTHORIZED, "Thông tin xác thực không hợp lệ."); }
    public static ApiException forbidden() { return new ApiException(HttpStatus.FORBIDDEN, "Bạn không có quyền thực hiện thao tác này."); }
    public static ApiException notFound() { return new ApiException(HttpStatus.NOT_FOUND, "Không tìm thấy thông tin."); }
    public static ApiException badRequest(String message) { return new ApiException(HttpStatus.BAD_REQUEST, message); }
}

@RestControllerAdvice
class ApiErrorHandler {
    private final ObjectMapper json;
    ApiErrorHandler(ObjectMapper json) { this.json = json; }
    @ExceptionHandler(HttpMessageNotReadableException.class)
    void unreadable(HttpMessageNotReadableException e, HttpServletResponse response) throws IOException {
        boolean transport = e.getCause() instanceof IOException && !(e.getCause() instanceof JsonProcessingException);
        IngestDiagnostics.failure(transport ? "BODY_IO" : "INVALID_JSON", e);
        // Tomcat may already have committed an error after a client disconnect.
        // Do not sendError/write a second response in that case.
        if (!response.isCommitted()) {
            response.setStatus(400); response.setContentType("application/json;charset=UTF-8");
            json.writeValue(response.getOutputStream(), Map.of("message", "Không đọc được dữ liệu yêu cầu. Kiểm tra kết nối và định dạng JSON."));
        }
    }
    @ExceptionHandler(ApiException.class)
    ResponseEntity<?> api(ApiException e) {
        IngestDiagnostics.failure("API_REJECTED", e);
        return ResponseEntity.status(e.status).body(e.reason == null ? Map.of("message", e.getMessage())
            : Map.of("message", e.getMessage(), "reason", e.reason));
    }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<?> validation(MethodArgumentNotValidException e) {
        IngestDiagnostics.failure("VALIDATION", e);
        return ResponseEntity.badRequest().body(Map.of("message", "Dữ liệu không hợp lệ. Kiểm tra độ dài và định dạng các trường."));
    }
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<?> duplicate(DataIntegrityViolationException e) {
        IngestDiagnostics.failure("SQL_CONSTRAINT", e);
        return ResponseEntity.status(409).body(Map.of("message", "Thông tin đã tồn tại hoặc vừa được cập nhật. Hãy tải lại."));
    }
    @ExceptionHandler({org.springframework.dao.DataAccessResourceFailureException.class,
        org.springframework.transaction.CannotCreateTransactionException.class, org.springframework.transaction.TransactionTimedOutException.class,
        org.springframework.dao.TransientDataAccessException.class})
    ResponseEntity<?> sqlUnavailable(RuntimeException e) {
        IngestDiagnostics.failure("SQL_UNAVAILABLE", e);
        return ResponseEntity.status(503).body(Map.of("message", "Không thể truy cập cơ sở dữ liệu. Vui lòng thử lại."));
    }
}
