package com.finel.backend.auth;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.time.Instant;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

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
class CsrfAuthenticatedCookieTest {
    @Autowired MockMvc mvc;
    @Autowired JwtEncoder encoder;
    @Autowired PasswordEncoder passwordEncoder;
    @MockBean AdminRepository adminRepository;
    @MockBean CategoryRepository categoryRepository;
    @MockBean InquiryRepository inquiryRepository;
    @MockBean ProductRepository productRepository;
    @MockBean JavaMailSender mailSender;

    private Cookie loginCookie() throws Exception {
        Admin admin = Admin.create("admin", passwordEncoder.encode("correct-password"));
        ReflectionTestUtils.setField(admin, "id", 1);
        when(adminRepository.findByUsername("admin")).thenReturn(Optional.of(admin));
        Cookie csrf = issueCsrf();
        return mvc.perform(post("/api/auth/login").cookie(csrf).header("X-XSRF-TOKEN", csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"correct-password\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie("auth_token");
    }

    private Cookie issueCsrf() throws Exception {
        var response = mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk())
                .andExpect(cookie().exists("XSRF-TOKEN")).andReturn().getResponse();
        Cookie csrf = response.getCookie("XSRF-TOKEN");
        org.assertj.core.api.Assertions.assertThat(csrf.getValue())
                .isEqualTo(com.jayway.jsonpath.JsonPath.<String>read(response.getContentAsString(), "$.token"));
        return csrf;
    }

    private void rejected(MockHttpServletRequestBuilder request) throws Exception {
        mvc.perform(request).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errorCode").value("CSRF_INVALID"));
    }

    @Test void authenticatedWritesRequireMatchingCsrfCredentials() throws Exception {
        Cookie auth = loginCookie();
        Cookie csrf = issueCsrf();
        Cookie other = issueCsrf();
        String path = "/api/products/999999";
        rejected(delete(path).cookie(auth));
        rejected(delete(path).cookie(auth, csrf));
        rejected(delete(path).cookie(auth, csrf).param("_csrf", csrf.getValue()));
        rejected(delete(path).cookie(auth, new Cookie("XSRF-TOKEN", "")).header("X-XSRF-TOKEN", ""));
        rejected(delete(path).cookie(auth).header("X-XSRF-TOKEN", csrf.getValue()));
        for (String value : new String[]{"", "wrong", other.getValue()}) {
            rejected(delete(path).cookie(auth, csrf).header("X-XSRF-TOKEN", value));
        }
        rejected(put(path).cookie(auth));
        rejected(patch(path).cookie(auth));
        rejected(post("/api/products").cookie(auth));
        rejected(multipart("/api/uploads/images").file("file", new byte[]{1}).cookie(auth));

        // With valid credentials MVC handles the missing product, unsupported method or invalid body.
        mvc.perform(delete(path).cookie(auth, csrf).header("X-XSRF-TOKEN", csrf.getValue()))
                .andExpect(status().isNotFound());
        mvc.perform(put(path).cookie(auth, csrf).header("X-XSRF-TOKEN", csrf.getValue()))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(patch(path).cookie(auth, csrf).header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON).content("{")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/products").cookie(auth, csrf).header("X-XSRF-TOKEN", csrf.getValue())
                .contentType(MediaType.APPLICATION_JSON).content("{")).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/uploads/images").file("file", new byte[0])
                .cookie(auth, csrf).header("X-XSRF-TOKEN", csrf.getValue())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/auth/verify").cookie(auth)).andExpect(status().isOk());
        mvc.perform(options(path).cookie(auth)).andExpect(status().isOk());
        mvc.perform(post("/api/inquiries").cookie(auth).contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest());
    }

    @Test void missingCredentialsPreserveCsrfBeforeAuthorization() throws Exception {
        rejected(post("/api/auth/login"));
        rejected(delete("/api/products/999999"));
        Cookie csrf = issueCsrf();
        mvc.perform(delete("/api/products/999999").cookie(csrf).header("X-XSRF-TOKEN", csrf.getValue()))
                .andExpect(status().isUnauthorized());
    }

    @Test void invalidCredentialsFailBeforeCsrf() throws Exception {
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuedAt(now.minusSeconds(600)).expiresAt(now.minusSeconds(300))
                .subject("admin").claim("id", 1).claim("username", "admin").build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        String expired = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        for (String value : new String[]{"garbage", expired}) {
            Cookie invalid = new Cookie("auth_token", value);
            mvc.perform(get("/actuator/health").cookie(invalid)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("UP")).andExpect(cookie().doesNotExist("JSESSIONID"));
            mvc.perform(get("/api/auth/csrf").cookie(invalid)).andExpect(status().isOk())
                    .andExpect(cookie().exists("XSRF-TOKEN"));
            mvc.perform(delete("/api/products/999999").cookie(invalid))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.success").value(false));
        }
    }
}
