package vn.iot.thermo;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.web.*;
import static org.assertj.core.api.Assertions.*;

@ExtendWith(OutputCaptureExtension.class)
class IngestDiagnosticsTest {
    @Test void committedResponseIsNeverWrittenAgain() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.getOutputStream().write("already committed".getBytes()); response.flushBuffer();
        var e = new HttpMessageNotReadableException("I/O error", new IOException("private content"), new org.springframework.http.server.ServletServerHttpRequest(new MockHttpServletRequest()));
        new ApiErrorHandler(new ObjectMapper()).unreadable(e, response);
        assertThat(response.getContentAsString()).isEqualTo("already committed");
        assertThat(response.getStatus()).isEqualTo(200);
    }
    @Test void traceIsSanitizedDoesNotLeakSecretsAndIsClearedAfterException(CapturedOutput output) throws Exception {
        var filter = new IngestDiagnostics();
        var request = new MockHttpServletRequest("POST", "/api/ingest/temperature");
        request.addHeader("X-Request-Id", "bad\r\nDO-NOT-LOG-THIS");
        request.addHeader("Authorization", "Bearer PRIVATE-TOKEN-DO-NOT-LOG");
        request.addHeader("X-Device-Id", "fake\r\nINJECTED");
        var response = new MockHttpServletResponse();
        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            IngestDiagnostics.stage("FIREBASE_WRITE"); throw new IOException("PRIVATE-EXCEPTION-DO-NOT-LOG");
        })).isInstanceOf(IOException.class);
        assertThat(response.getHeader("X-Request-Id")).matches("[a-f0-9-]{36}");
        assertThat(output.getOut()).contains("lastPhase=FIREBASE_WRITE", "claimedDevice=unverified")
            .doesNotContain("PRIVATE-TOKEN", "DO-NOT-LOG-THIS", "PRIVATE-EXCEPTION", "INJECTED");
        // If the failed thread-local leaked, this call would corrupt the previous trace.
        IngestDiagnostics.failure("LEAKED", new IllegalStateException());
        var next = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/api/ingest/status"), next, (req, res) -> ((jakarta.servlet.http.HttpServletResponse)res).setStatus(401));
        assertThat(output.getOut()).doesNotContain("failure=LEAKED");
        assertThat(output.getOut()).contains("endpoint=status", "lastPhase=READ_BODY_OR_DISPATCH");
    }
    @Test void committedHttpErrorIsNotDescribedAsASqlCommitAndDoesNotLogSecrets() throws Exception {
        var logger=(Logger)LoggerFactory.getLogger(IngestDiagnostics.class);
        var records=new ListAppender<ILoggingEvent>(); records.start(); logger.addAppender(records);
        try {
            var request=new MockHttpServletRequest("POST","/api/ingest/temperature");
            request.addHeader("Authorization","Bearer private-test-token");
            var response=new MockHttpServletResponse();
            new IngestDiagnostics().doFilter(request,response,(incoming,outgoing)->{
                response.setStatus(400); response.getWriter().write("private-test-body"); response.flushBuffer();
            });
            String messages=String.join("\n",records.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
            assertThat(messages).contains("status=400 httpResponseCommitted=true")
                .doesNotContain(" committed=","private-test-token","private-test-body");
        } finally { logger.detachAppender(records); records.stop(); }
    }
}
