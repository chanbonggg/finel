package com.finel.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.finel.backend.category.CategoryRepository;
import com.finel.backend.inquiry.InquiryRepository;
import com.finel.backend.product.ProductRepository;
import jakarta.servlet.http.Cookie;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class UnauthenticatedSessionTest {
    @Autowired MockMvc mvc;
    @MockBean AdminRepository adminRepository;
    @MockBean CategoryRepository categoryRepository;
    @MockBean InquiryRepository inquiryRepository;
    @MockBean ProductRepository productRepository;
    @MockBean JavaMailSender mailSender;

    @Autowired PasswordEncoder passwords;

    private static final ResultMatcher NO_SESSION = result -> {
        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(result.getResponse().getCookie("JSESSIONID")).isNull();
        assertThat(result.getResponse().getHeaders("Set-Cookie"))
                .noneMatch(header -> header.regionMatches(true, 0, "JSESSIONID=", 0, 11));
    };

    @ParameterizedTest
    @CsvSource({"*/*,false", "application/json,false", "*/*,true", "application/json,true"})
    void protectedReadsNeverSaveRequests(String accept, boolean ajax) throws Exception {
        for (int i = 0; i < 5; i++) {
            var request = get("/api/inquiries").accept(accept);
            if (ajax) request.header("X-Requested-With", "XMLHttpRequest");
            mvc.perform(request).andExpect(status().isUnauthorized()).andExpect(NO_SESSION);
        }
    }

    @Test
    void loginAndLogoutUseOnlyCookiesAndAuthenticationIsRequestScoped() throws Exception {
        Cookie csrf = mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk()).andExpect(NO_SESSION)
                .andReturn().getResponse().getCookie("XSRF-TOKEN");
        String password = UUID.randomUUID().toString();
        String body = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
                java.util.Map.of("username", "admin", "password", password));
        var login = post("/api/auth/login").cookie(csrf).header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON).content(body)
                .with(request -> { request.setRemoteAddr("192.0.2.41"); return request; });
        mvc.perform(login).andExpect(status().isUnauthorized()).andExpect(NO_SESSION);

        Admin admin = Admin.create("admin", passwords.encode(password));
        ReflectionTestUtils.setField(admin, "id", 1);
        when(adminRepository.findByUsername("admin")).thenReturn(Optional.of(admin));
        Cookie auth = mvc.perform(login).andExpect(status().isOk()).andExpect(NO_SESSION)
                .andExpect(cookie().httpOnly("auth_token", true)).andReturn().getResponse().getCookie("auth_token");
        mvc.perform(get("/api/auth/verify").cookie(auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.user.id").value(1)).andExpect(NO_SESSION);
        mvc.perform(get("/api/auth/verify")).andExpect(status().isUnauthorized()).andExpect(NO_SESSION);
        mvc.perform(delete("/api/products/1").cookie(auth)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("CSRF_INVALID")).andExpect(NO_SESSION);
        mvc.perform(get("/api/auth/logout").cookie(auth)).andExpect(status().isOk())
                .andExpect(cookie().maxAge("auth_token", 0)).andExpect(NO_SESSION);
    }

    @Test
    void anonymousCsrfFailureDoesNotCreateSession() throws Exception {
        mvc.perform(delete("/api/products/1")).andExpect(status().isForbidden()).andExpect(NO_SESSION);
    }

    @Test
    void firstIncludeHiddenValueControlsAuthentication() throws Exception {
        Cookie invalid = new Cookie("auth_token", "invalid");
        mvc.perform(get("/api/products").param("includeHidden", "false", "true").cookie(invalid))
                .andExpect(status().isOk()).andExpect(NO_SESSION);
        mvc.perform(get("/api/products").param("includeHidden", "true", "false").cookie(invalid))
                .andExpect(status().isUnauthorized()).andExpect(NO_SESSION);
        mvc.perform(get("/api/inquiries").cookie(invalid)).andExpect(status().isUnauthorized()).andExpect(NO_SESSION);
    }
}
