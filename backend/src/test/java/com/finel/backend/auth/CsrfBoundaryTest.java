package com.finel.backend.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.finel.backend.category.CategoryRepository;
import com.finel.backend.inquiry.InquiryRepository;
import com.finel.backend.product.ProductRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class CsrfBoundaryTest {
    @Autowired MockMvc mvc;
    @MockBean AdminRepository adminRepository;
    @MockBean CategoryRepository categoryRepository;
    @MockBean InquiryRepository inquiryRepository;
    @MockBean ProductRepository productRepository;
    @MockBean JavaMailSender mailSender;

    private void csrfForbidden(MockHttpServletRequestBuilder b) throws Exception {
        mvc.perform(b.contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.errorCode").value("CSRF_INVALID"));
    }

    @Test void postInquiriesIsExempt() throws Exception {
        // not 403: reaches the controller (empty body -> validation 400)
        mvc.perform(post("/api/inquiries").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest());
    }
    @Test void otherMethodsOnInquiriesRequireCsrf() throws Exception {
        csrfForbidden(put("/api/inquiries"));
        csrfForbidden(patch("/api/inquiries"));
        csrfForbidden(delete("/api/inquiries"));
    }
    @Test void getInquiriesStillRequiresAuth() throws Exception {
        mvc.perform(get("/api/inquiries")).andExpect(status().isUnauthorized());
    }
    @Test void postVariantsAreNotExempt() throws Exception {
        csrfForbidden(post("/api/inquiries/"));
        csrfForbidden(post("/api/inquiries/1"));
        csrfForbidden(post("/api/inquiriesX"));
        csrfForbidden(post("/api/Inquiries"));
        csrfForbidden(post("/API/INQUIRIES"));
        csrfForbidden(post("/api/inquiries//"));
        csrfForbidden(post("/api/inquiries.json"));
    }
    @Test void adminMutationsWithoutCsrfAreForbidden() throws Exception {
        csrfForbidden(post("/api/products"));
        csrfForbidden(patch("/api/products/1"));
        csrfForbidden(delete("/api/products/1"));
        csrfForbidden(post("/api/categories"));
        csrfForbidden(delete("/api/categories/1"));
        csrfForbidden(delete("/api/inquiries/1"));
        csrfForbidden(post("/api/uploads/images"));
        csrfForbidden(post("/api/auth/login"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "/api/auth/log%2569n", "/api/auth/%2e%2e/login", "/api/auth/login;jsessionid=test",
            "/api/auth/Login", "/api/auth//login", "/api/auth/log%00in"
    })
    void abnormalPathsDoNotReachLoginController(String path) throws Exception {
        var csrf = mvc.perform(get("/api/auth/csrf")).andReturn().getResponse().getCookie("XSRF-TOKEN");
        mvc.perform(post(java.net.URI.create(path)).cookie(csrf).header("X-XSRF-TOKEN", csrf.getValue())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().is4xxClientError())
                .andExpect(result -> org.assertj.core.api.Assertions.assertThat(result.getHandler())
                        .isNull());
    }
}
