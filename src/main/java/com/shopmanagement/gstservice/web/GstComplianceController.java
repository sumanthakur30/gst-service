package com.shopmanagement.gstservice.web;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.shopmanagement.gstservice.api.GstApi.GstrFilingPackResponse;
import com.shopmanagement.gstservice.api.GstApi.GstrFilingUploadResponse;
import com.shopmanagement.gstservice.api.GstApi.GstrSummaryRequest;
import com.shopmanagement.gstservice.api.GstApi.GstrSummaryResponse;
import com.shopmanagement.gstservice.service.GstComplianceService;
import com.shopmanagement.gstservice.service.GstFilingUploadService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/v1/gst/compliance")
@Tag(name = "GST Compliance")
public class GstComplianceController {

    private final GstComplianceService complianceService;
    private final GstFilingUploadService filingUploadService;

    public GstComplianceController(
            GstComplianceService complianceService, GstFilingUploadService filingUploadService) {
        this.complianceService = complianceService;
        this.filingUploadService = filingUploadService;
    }

    @PostMapping("/gstr-summary")
    @Operation(summary = "Incomplete GSTR-1 / 3B / HSN prep summary from tax snapshots (filingReady=false; not GSTN filing)")
    public GstrSummaryResponse gstrSummary(@Valid @RequestBody GstrSummaryRequest request) {
        return complianceService.buildGstrSummary(request);
    }

    @PostMapping("/gstr-filing-pack")
    @Operation(summary = "Incomplete GSTR-1 / 3B prep JSON — not filing-ready, not live GSTN upload or auto-submit")
    public GstrFilingPackResponse gstrFilingPack(@Valid @RequestBody GstrSummaryRequest request) {
        return complianceService.buildGstrFilingPack(request);
    }

    @PostMapping("/gstr-filing-upload")
    @Operation(summary = "Push incomplete prep pack to configured GSP only. Refuses without GST_GSP_BASE_URL. Never invents ARN or claims portal filed.")
    public GstrFilingUploadResponse gstrFilingUpload(@Valid @RequestBody GstrSummaryRequest request) {
        return filingUploadService.upload(request);
    }

    @PostMapping("/gst-recon-thin")
    @Operation(summary = "Thin books vs portal recon; ITC from PURCHASE_INVOICE snapshots (or override). Not a GSTN filing.")
    public com.shopmanagement.gstservice.api.GstApi.GstrReconResponse gstReconThin(
            @Valid @RequestBody com.shopmanagement.gstservice.api.GstApi.GstrReconRequest request) {
        return complianceService.buildThinRecon(request);
    }
}
