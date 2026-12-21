package com.finel.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.springframework.test.web.servlet.ResultMatcher;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.finel.backend.category.CategoryRepository;
import com.finel.backend.inquiry.InquiryRepository;
import com.finel.backend.product.ProductRepository;
import jakarta.servlet.http.Cookie;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class CsrfCookieLifecycleTest {
    @Autowired MockMvc mvc;
    @Autowired PasswordEncoder passwordEncoder;
    @MockBean AdminRepository adminRepository;
    @MockBean CategoryRepository categoryRepository;
    @MockBean InquiryRepository inquiryRepository;
    @MockBean ProductRepository productRepository;
    @MockBean JavaMailSender mailSender;

    private static final ResultMatcher STATELESS = result -> {
        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(result.getResponse().getCookie("JSESSIONID")).isNull();
        assertThat(result.getResponse().getHeaders("Set-Cookie"))
                .noneMatch(header -> header.startsWith("JSESSIONID=") || header.startsWith("XSRF-TOKEN="));
    };

    @Test void cachedTokenSurvivesVerifyAndConsecutiveWrites() throws Exception {
        Admin admin = Admin.create("admin", passwordEncoder.encode("correct-password"));
        ReflectionTestUtils.setField(admin, "id", 1);
        when(adminRepository.findByUsername("admin")).thenReturn(Optional.of(admin));
        var issued = mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk())
                .andExpect(cookie().doesNotExist("JSESSIONID")).andReturn().getResponse();
        Cookie csrf = issued.getCookie("XSRF-TOKEN");
        String token = com.jayway.jsonpath.JsonPath.read(issued.getContentAsString(), "$.token");
        Cookie auth = mvc.perform(post("/api/auth/login").cookie(csrf).header("X-XSRF-TOKEN", token)
                        .with(request -> { request.setRemoteAddr("192.0.2.55"); return request; })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"correct-password\"}"))
                .andExpect(status().isOk()).andExpect(STATELESS)
                .andReturn().getResponse().getCookie("auth_token");

        for (int i = 0; i < 6; i++) {
            if (i == 3) {
                mvc.perform(get("/api/auth/verify").cookie(auth, csrf))
                        .andExpect(status().isOk()).andExpect(STATELESS);
            }
            mvc.perform(delete("/api/products/999999").cookie(auth, csrf).header("X-XSRF-TOKEN", token))
                    .andExpect(status().isNotFound()).andExpect(STATELESS);
        }

        mvc.perform(get("/api/auth/logout").cookie(auth, csrf))
                .andExpect(status().isOk()).andExpect(cookie().maxAge("auth_token", 0)).andExpect(STATELESS);
        mvc.perform(delete("/api/products/999999").cookie(csrf).header("X-XSRF-TOKEN", token))
                .andExpect(status().isUnauthorized()).andExpect(STATELESS);
        mvc.perform(get("/api/products").cookie(csrf)).andExpect(status().isOk()).andExpect(STATELESS);
    }
}
