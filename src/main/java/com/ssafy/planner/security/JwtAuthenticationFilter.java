package com.ssafy.planner.security;

import com.ssafy.planner.exception.ProblemResponseWriter;
import com.ssafy.planner.service.AuthSessionService;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {
    private static final Logger LOGGER = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    private final JwtService jwtService;
    private final AuthSessionService sessionService;
    private final AuthenticationEntryPoint authenticationEntryPoint;
    private final ProblemResponseWriter problemWriter;

    JwtAuthenticationFilter(
            JwtService jwtService,
            AuthSessionService sessionService,
            AuthenticationEntryPoint authenticationEntryPoint,
            ProblemResponseWriter problemWriter) {
        this.jwtService = jwtService;
        this.sessionService = sessionService;
        this.authenticationEntryPoint = authenticationEntryPoint;
        this.problemWriter = problemWriter;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.startsWith("Bearer ")) {
            String token = authorization.substring("Bearer ".length()).trim();
            var principal = jwtService.authenticate(token);
            boolean active;
            try {
                active = principal.isPresent() && sessionService.isActive(principal.get());
            } catch (DataAccessException exception) {
                // DB 장애를 401로 바꾸면 FE가 세션 만료로 보고 사용자를 내보내므로 500으로 구분한다.
                LOGGER.error("Session check failed: {}", exception.getClass().getName());
                problemWriter.write(request, response, HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                        HttpStatus.INTERNAL_SERVER_ERROR.getReasonPhrase(), "요청을 처리하는 중 오류가 발생했습니다.");
                return;
            }
            if (!active) {
                SecurityContextHolder.clearContext();
                authenticationEntryPoint.commence(request, response, null);
                return;
            }
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(
                            principal.get(),
                            null,
                            List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        }
        filterChain.doFilter(request, response);
    }
}
