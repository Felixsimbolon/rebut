package io.github.felixsimbolon.rebut.fakebank.admin;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** In DOWN mode every charge and payout endpoint answers 503 before any handler can record or change anything. */
@Configuration
class DownModeConfig implements WebMvcConfigurer {

    private final ModeState mode;

    DownModeConfig(ModeState mode) {
        this.mode = mode;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                if (mode.get() == BankMode.DOWN) {
                    response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
                    return false;
                }
                return true;
            }
        }).addPathPatterns("/charges", "/charges/**", "/payouts", "/payouts/**");
    }
}
