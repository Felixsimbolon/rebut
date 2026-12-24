package io.github.felixsimbolon.rebut.demo.account;

import io.github.felixsimbolon.rebut.demo.identity.SessionExpired;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** A login identity no longer honours ends here too, so the page asks for a new one. */
@RestControllerAdvice
class SessionExpiredAdvice {

    @ExceptionHandler(SessionExpired.class)
    ResponseEntity<Map<String, String>> expired(SessionExpired expired, HttpServletRequest request) {
        AuthController.endSession(request);
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", expired.getMessage()));
    }
}
