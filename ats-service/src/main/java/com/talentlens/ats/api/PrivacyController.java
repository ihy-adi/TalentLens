package com.talentlens.ats.api;

import java.util.UUID;

import com.talentlens.ats.application.PrivacyService;
import com.talentlens.ats.application.model.PrivacyModels.OwnData;
import com.talentlens.ats.application.model.PrivacyModels.PrivacyLink;
import com.talentlens.ats.application.model.PrivacyModels.TokenRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Privacy", description = "Lets candidates, who have no account, see and erase their own data.")
@RestController
@RequestMapping("/api/v1")
public class PrivacyController {

    private final PrivacyService privacy;

    public PrivacyController(PrivacyService privacy) {
        this.privacy = privacy;
    }

    @Operation(summary = "Create a privacy link for a candidate",
            description = "Valid for 7 days. A new link replaces the previous one. Admins only: it allows erasing.")
    @PostMapping("/candidates/{candidateId}/privacy-link")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public PrivacyLink createLink(@PathVariable UUID candidateId) {
        return privacy.createLink(candidateId);
    }

    @Operation(summary = "Show my data", description = "Needs no login, only the token of a privacy link.")
    @SecurityRequirements
    @PostMapping("/privacy/data")
    public OwnData show(@Valid @RequestBody TokenRequest request) {
        return privacy.show(request.token());
    }

    @Operation(summary = "Delete my data",
            description = "Needs no login, only the token of a privacy link. Erases everything everywhere, for good.")
    @SecurityRequirements
    @PostMapping("/privacy/erase")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void erase(@Valid @RequestBody TokenRequest request) {
        privacy.erase(request.token());
    }
}
