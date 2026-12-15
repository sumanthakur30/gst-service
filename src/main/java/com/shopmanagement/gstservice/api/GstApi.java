package com.shopmanagement.gstservice.api;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import com.shopmanagement.gstservice.model.DocumentType;
import com.shopmanagement.gstservice.model.RegistrationType;
import com.shopmanagement.gstservice.model.SupplyType;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class GstApi {

    private GstApi() {
    }

    public record GstRegistrationResponse(
            Long id,
            String legalName,
            String gstin,
            String stateCode,
            RegistrationType registrationType,
            boolean active,
            LocalDate effectiveFrom,
            LocalDate effectiveTo) {
    }

    public record GstRegistrationUpsert(
            @NotBlank @Size(max = 300) String legalName,
            @NotBlank @Size(min = 15, max = 15) String gstin,
            @NotBlank @Size(min = 2, max = 2) String stateCode,
            RegistrationType registrationType,
            Boolean active,
            LocalDate effectiveFrom) {
    }

    public record HsnSacResponse(Long id, String code, String description, String type, String chapter) {
    }

    public record GstinValidateRequest(@NotBlank String gstin) {
    }

    public record GstinValidateResponse(
            boolean validFormat,
            String normalizedGstin,
            String stateCode,
            String message) {
    }

    /** Normalized GSTIN lookup for customer/party auto-fill. */
    public record GstinDetailsResponse(
            String gstin,
            String legalName,
            String tradeName,
            String customerName,
            String pan,
            String registrationDate,
            String registrationType,
            String gstStatus,
            String addressLine1,
            String addressLine2,
            String city,
            String state,
            String stateCode,
            String pincode,
            String constitutionType,
            boolean found) {
    }

    public record TaxLineRequest(
            int lineNo,
            Long productId,
            String hsnSac,
            @NotNull Double quantity,
            @NotNull Double unitPrice,
            Double gstPercent,
            Double discountAmount,
            Double schemeDiscount,
            Double freeQuantity,
            Double cessPercent,
            Double mrp,
            String batchRef,
            String taxCategoryCode,
            Boolean taxInclusive,
            Boolean reverseCharge,
            String freeProductHsn,
            Double freeProductGstPercent,
            Boolean compositeSupply) {

        public TaxLineRequest(
                int lineNo,
                Long productId,
                String hsnSac,
                Double quantity,
                Double unitPrice,
                Double gstPercent,
                Double discountAmount,
                Double schemeDiscount,
                Double freeQuantity,
                Double cessPercent,
                Double mrp,
                String batchRef,
                String taxCategoryCode,
                Boolean taxInclusive,
                Boolean reverseCharge) {
            this(lineNo, productId, hsnSac, quantity, unitPrice, gstPercent, discountAmount, schemeDiscount,
                    freeQuantity, cessPercent, mrp, batchRef, taxCategoryCode, taxInclusive, reverseCharge,
                    null, null, null);
        }
    }

    public record TaxCalculateRequest(
            boolean applyGst,
            String sellerStateCode,
            String customerStateCode,
            String sellerGstin,
            String customerGstin,
            Double headerDiscount,
            Double incomingTaxAmount,
            List<@Valid TaxLineRequest> lines,
            String businessType,
            String customerGstType,
            String pricingMode,
            LocalDate transactionDate,
            Double invoiceLevelDiscount,
            Boolean discountBeforeTax,
            Boolean reverseCharge,
            Map<String, String> businessAttributes) {
    }

    public record TaxLineResult(
            int lineNo,
            Double gstPercentApplied,
            double taxableValue,
            double taxAmount,
            double lineTotal,
            boolean taxInclusive,
            Double cessAmount,
            String supplyNature,
            String ruleApplied,
            String hsnSac) {
    }

    public record TaxCalculateResponse(
            boolean gstEnabled,
            boolean interState,
            double subtotalAmount,
            double discountAmount,
            double taxableAmount,
            double taxAmount,
            double cgstAmount,
            double sgstAmount,
            double igstAmount,
            double totalAmount,
            List<TaxLineResult> lines,
            Double cessAmount,
            Double roundOff,
            String businessType,
            List<String> validationWarnings) {
    }

    public record TaxValidationRequest(
            String gstin,
            String stateCode,
            String hsnSac,
            String sellerStateCode,
            String customerStateCode,
            String customerGstType) {
    }

    public record TaxValidationResponse(
            boolean valid,
            List<String> errors,
            List<String> warnings) {
    }

    public record GstSlabResponse(String slabCode, double gstRatePercent, double cessPercent, String supplyNature) {
    }

    /**
     * Period request for GSTR prep. When the tenant has more than one active GST registration,
     * {@code gstRegistrationId} is required — otherwise the API returns 400.
     */
    public record GstrSummaryRequest(
            @NotNull LocalDate fromDate,
            @NotNull LocalDate toDate,
            Long gstRegistrationId) {
    }

    public record GstrDocumentRow(
            Long snapshotId,
            String documentNumber,
            LocalDate documentDate,
            String documentType,
            String supplyType,
            String buyerGstin,
            double taxableValue,
            double cgst,
            double sgst,
            double igst,
            double cess,
            double grandTotal) {
    }

    /**
     * Books aggregation for GSTR prep. {@code filingReady} is always false — packs are incomplete
     * prep JSON, not GSTN-validated returns.
     */
    public record GstrSummaryResponse(
            LocalDate fromDate,
            LocalDate toDate,
            double taxableValue,
            double cgst,
            double sgst,
            double igst,
            double cess,
            int documentCount,
            String gstr1Json,
            String gstr3bJson,
            String hsnSummaryJson,
            List<GstrDocumentRow> documents,
            boolean filingReady,
            String disclaimer,
            List<String> incompletenessNotes,
            double itcEligibleFromPurchases,
            int outwardDocumentCount,
            int inwardDocumentCount,
            Long gstRegistrationId) {
    }

    /** Thin books-vs-portal recon (portal values are manual stubs until GSP 2A/2B). */
    public record GstrReconRequest(
            @NotNull LocalDate fromDate,
            @NotNull LocalDate toDate,
            Long gstRegistrationId,
            Double portalGstr1Taxable,
            Double portalGstr1Tax,
            Double portal3bLiability,
            Double portalItcAvailable,
            Double itcBooksEstimate) {
    }

    public record GstrReconLine(
            String metric,
            double booksValue,
            Double portalValue,
            Double difference,
            String note) {
    }

    public record GstrReconResponse(
            LocalDate fromDate,
            LocalDate toDate,
            double booksTaxable,
            double booksOutputTax,
            int booksDocumentCount,
            Double itcBooksEstimate,
            List<GstrReconLine> lines,
            String disclaimer,
            boolean filingReady,
            double itcFromPurchaseSnapshots) {
    }

    /**
     * Incomplete GSTR-1 / 3B prep pack — not filing-ready and not a live GSTN upload or auto-submit.
     */
    public record GstrFilingPackResponse(
            LocalDate fromDate,
            LocalDate toDate,
            String returnPeriod,
            int documentCount,
            String gstr1FilingJson,
            String gstr3bFilingJson,
            String disclaimer,
            boolean filingReady,
            List<String> incompletenessNotes,
            String gstin,
            double itcEligibleFromPurchases,
            Long gstRegistrationId) {
    }

    /**
     * Adapter push of the existing filing pack. {@code accepted} is true only when the GSP
     * returns an ARN. This service never invents an ARN.
     */
    public record GstrFilingUploadResponse(
            boolean accepted,
            String status,
            String arn,
            String message,
            String disclaimer) {
    }

    public record TaxReverseRequest(
            @NotNull Long snapshotId,
            String reason) {
    }

    public record BranchMapResponse(
            Long id,
            Long gstRegistrationId,
            String gstin,
            Long branchId,
            String shopId,
            boolean isDefault) {
    }

    public record BranchMapUpsert(
            @NotNull Long gstRegistrationId,
            Long branchId,
            @NotBlank @Size(max = 64) String shopId,
            Boolean isDefault) {
    }

    public record InvoiceNumberRequest(
            @NotNull Long gstRegistrationId,
            @NotNull LocalDate documentDate,
            @Size(max = 20) String seriesPrefix) {
    }

    public record InvoiceNumberResponse(
            String financialYear,
            String invoiceNumber,
            long sequence) {
    }

    public record TaxDocumentPostRequest(
            @NotBlank @Size(max = 40) String sourceService,
            @NotBlank @Size(max = 40) String sourceType,
            @NotBlank @Size(max = 64) String sourceId,
            @Size(max = 64) String sourceNumber,
            @NotNull DocumentType documentType,
            @NotNull LocalDate documentDate,
            @Size(max = 64) String shopId,
            Long sellerGstRegistrationId,
            /**
             * Counterparty GSTIN. For outward docs = buyer; for {@link DocumentType#PURCHASE_INVOICE}
             * = supplier GSTIN (stock/GRN/AP callers).
             */
            String buyerGstin,
            String buyerStateCode,
            String placeOfSupplyState,
            SupplyType supplyType,
            Boolean assignInvoiceNumber,
            @Size(max = 20) String invoiceSeriesPrefix,
            @Valid @NotNull TaxCalculateRequest tax) {
    }

    /**
     * Purchase / GRN inward tax document. Persists as {@link DocumentType#PURCHASE_INVOICE} and feeds
     * books ITC in GSTR-3B prep (table 4 proxy). Not a portal filing.
     */
    public record PurchaseDocumentPostRequest(
            @NotBlank @Size(max = 40) String sourceService,
            @NotBlank @Size(max = 40) String sourceType,
            @NotBlank @Size(max = 64) String sourceId,
            @Size(max = 64) String sourceNumber,
            @NotNull LocalDate documentDate,
            @Size(max = 64) String shopId,
            Long sellerGstRegistrationId,
            /** Supplier GSTIN (stored on snapshot buyerGstin for counterparty). */
            String supplierGstin,
            String supplierStateCode,
            String placeOfSupplyState,
            @Valid @NotNull TaxCalculateRequest tax) {
    }

    public record TaxDocumentSnapshotResponse(
            Long id,
            String sourceService,
            String sourceType,
            String sourceId,
            String sourceNumber,
            DocumentType documentType,
            LocalDate documentDate,
            Long sellerGstRegistrationId,
            String buyerGstin,
            SupplyType supplyType,
            double subtotal,
            double discount,
            double taxableValue,
            double totalTax,
            double cgst,
            double sgst,
            double igst,
            double grandTotal,
            String snapshotHash,
            Long originalSnapshotId,
            List<TaxLineSnapshotResponse> lines) {
    }

    public record TaxLineSnapshotResponse(
            int lineNo,
            Long productId,
            String description,
            String hsnSac,
            double quantity,
            double unitPrice,
            double discount,
            double taxableValue,
            Double gstRatePercent,
            double cgst,
            double sgst,
            double igst,
            double lineTotal,
            boolean taxInclusive) {
    }

    public record CreditNotePostRequest(
            @NotNull Long originalSnapshotId,
            @NotBlank @Size(max = 40) String sourceService,
            @NotBlank @Size(max = 40) String sourceType,
            @NotBlank @Size(max = 64) String sourceId,
            @Size(max = 64) String sourceNumber,
            @NotNull LocalDate documentDate,
            @NotNull Double returnAmount,
            String reason) {
    }

    /** Purchase / sales debit note for GSTR CDNR (positive tax amounts). */
    public record DebitNotePostRequest(
            @NotNull Long originalSnapshotId,
            @NotBlank @Size(max = 40) String sourceService,
            @NotBlank @Size(max = 40) String sourceType,
            @NotBlank @Size(max = 64) String sourceId,
            @Size(max = 64) String sourceNumber,
            @NotNull LocalDate documentDate,
            @NotNull Double debitAmount,
            String reason) {
    }
}
