package io.github.felixsimbolon.rebut.demo.account;

import io.github.felixsimbolon.rebut.demo.identity.IdentityClient;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

/**
 * Who may call what. The demo is the backend of its own pages: it holds the browser's session, and behind it each
 * call to the gateway carries the token identity gave that login.
 */
@Configuration
class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, SecurityContextRepository contexts, IdentityClient identity,
            @Value("${rebut.demo.lock-controls:false}") boolean lockControls) throws Exception {
        // The cookie is readable by the page's script on purpose: the script copies it into a header, which a page on
        // another site cannot do. The session cookie next to it is HttpOnly.
        CookieCsrfTokenRepository csrf = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrf.setCookieCustomizer(cookie -> cookie.sameSite("Lax"));
        http
                .csrf(c -> c.csrfTokenRepository(csrf).csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
                .addFilterAfter(new CsrfCookieFilter(), BasicAuthenticationFilter.class)
                .securityContext(c -> c.securityContextRepository(contexts))
                .requestCache(c -> c.disable())
                .authorizeHttpRequests(a -> {
                    // On a public deploy the load test page's controls (start or stop a rush, kill or start a
                    // container through the Docker socket) are for the admin only; watching the page stays open.
                    if (lockControls) {
                        a.requestMatchers(HttpMethod.POST, "/api/rush", "/api/rush/stop",
                                "/api/services/*/kill", "/api/services/*/start").hasRole("ADMIN");
                    }
                    a
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/store/events", "/api/store/events/*",
                                "/api/store/events/*/categories", "/api/store/events/*/categories/*/seats",
                                "/api/store/events/*/queue/draw", "/api/store/events/*/listings").permitAll()
                        .requestMatchers("/api/store/**").authenticated()
                        .anyRequest().permitAll();
                })
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((request, response, ex) ->
                                json(response, HttpStatus.UNAUTHORIZED, "Log in to do this."))
                        .accessDeniedHandler((request, response, ex) -> json(response, HttpStatus.FORBIDDEN,
                                ex instanceof CsrfException
                                        ? "The page's security token is missing or out of date. Reload the page and try again."
                                        : "This needs an admin account.")))
                .logout(l -> l.logoutUrl("/api/logout")
                        .addLogoutHandler(revokeTokens(identity))
                        .logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)));
        return http.build();
    }

    /** Logging out ends the login at identity too, so its refresh token is worthless from here on. */
    private static LogoutHandler revokeTokens(IdentityClient identity) {
        return (request, response, authentication) -> {
            if (authentication != null && authentication.getPrincipal() instanceof AccountPrincipal who
                    && who.tokens() != null) {
                try {
                    identity.logOut(who.tokens().close());
                } catch (IOException e) {
                    log.warn("Identity could not be told about a log out; the refresh token runs out on its own", e);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
    }

    private static void json(HttpServletResponse response, HttpStatus status, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"message\":\"" + message.replace("\"", "'") + "\"}");
    }
}
