package com.talentlens.common.error;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

class GlobalExceptionHandlerTest {

    private final MockMvc mvc;

    GlobalExceptionHandlerTest() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    @Test
    void apiExceptionBecomesProblemDetailWithItsStatusAndType() throws Exception {
        mvc.perform(get("/stage"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(ProblemTypes.BASE + "invalid-stage-transition"))
                .andExpect(jsonPath("$.title").value("Invalid stage transition"))
                .andExpect(jsonPath("$.status").value(422))
                .andExpect(jsonPath("$.detail").value("Cannot move application from APPLIED to OFFER."))
                .andExpect(jsonPath("$.instance").value("/stage"))
                .andExpect(jsonPath("$.errors").isEmpty());
    }

    @Test
    void validationFailureListsFieldErrors() throws Exception {
        mvc.perform(post("/jobs").contentType(MediaType.APPLICATION_JSON).content("{\"title\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ProblemTypes.VALIDATION.toString()))
                .andExpect(jsonPath("$.errors[0].field").value("title"));
    }

    @Test
    void malformedJsonGetsMalformedRequestType() throws Exception {
        mvc.perform(post("/jobs").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(ProblemTypes.MALFORMED_REQUEST.toString()))
                .andExpect(jsonPath("$.errors").isEmpty());
    }

    @Test
    void springMvcErrorsGetTheSameShape() throws Exception {
        mvc.perform(post("/stage"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.type").value(ProblemTypes.BASE + "http-405"))
                .andExpect(jsonPath("$.instance").value("/stage"))
                .andExpect(jsonPath("$.errors").isEmpty());
    }

    @Test
    void accessDeniedFromMethodSecurityBecomes403() throws Exception {
        mvc.perform(get("/forbidden"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value(ProblemTypes.FORBIDDEN.toString()));
    }

    @Test
    void unexpectedExceptionDoesNotLeakItsMessage() throws Exception {
        mvc.perform(get("/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred."));
    }

    @RestController
    static class TestController {

        @GetMapping("/stage")
        void stage() {
            throw ApiException.businessRule("invalid-stage-transition", "Invalid stage transition",
                    "Cannot move application from APPLIED to OFFER.");
        }

        @PostMapping("/jobs")
        void createJob(@Valid @RequestBody JobRequest request) {
        }

        @GetMapping("/forbidden")
        void forbidden() {
            throw new AccessDeniedException("nope");
        }

        @GetMapping("/boom")
        void boom() {
            throw new IllegalStateException("internal detail: connection pool exhausted on db-7");
        }
    }

    record JobRequest(@NotBlank String title) {
    }
}
