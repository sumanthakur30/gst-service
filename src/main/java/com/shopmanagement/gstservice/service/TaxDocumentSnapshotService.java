package com.shopmanagement.gstservice.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopmanagement.gstservice.api.GstApi.CreditNotePostRequest;
import com.shopmanagement.gstservice.api.GstApi.DebitNotePostRequest;
import com.shopmanagement.gstservice.api.GstApi.InvoiceNumberResponse;
import com.shopmanagement.gstservice.api.GstApi.PurchaseDocumentPostRequest;
import com.shopmanagement.gstservice.api.GstApi.TaxCalculateResponse;
import com.shopmanagement.gstservice.api.GstApi.TaxDocumentPostRequest;
import com.shopmanagement.gstservice.api.GstApi.TaxDocumentSnapshotResponse;
import com.shopmanagement.gstservice.api.GstApi.TaxLineRequest;
import com.shopmanagement.gstservice.api.GstApi.TaxLineResult;
import com.shopmanagement.gstservice.api.GstApi.TaxLineSnapshotResponse;
import com.shopmanagement.gstservice.exception.ConflictException;
import com.shopmanagement.gstservice.exception.NotFoundException;
import com.shopmanagement.gstservice.model.DocumentType;
import com.shopmanagement.gstservice.model.SupplyType;
import com.shopmanagement.gstservice.model.TaxDocumentSnapshot;
import com.shopmanagement.gstservice.model.TaxLineSnapshot;
import com.shopmanagement.gstservice.repository.GstRegistrationBranchMapRepository;
import com.shopmanagement.gstservice.repository.TaxDocumentSnapshotRepository;
import com.shopmanagement.gstservice.support.SnapshotHasher;
import com.shopmanagement.gstservice.support.TenantIds;

@Service
public class TaxDocumentSnapshotService {

    private final TaxDocumentSnapshotRepository snapshotRepository;
    private final GstRegistrationBranchMapRepository branchMapRepository;
    private final TaxCalculationService taxCalculationService;
    private final InvoiceSeriesService invoiceSeriesService;
    private final ObjectMapper objectMapper;

    public TaxDocumentSnapshotService(
            TaxDocumentSnapshotRepository snapshotRepository,
            GstRegistrationBranchMapRepository branchMapRepository,
            TaxCalculationService taxCalculationService,
            InvoiceSeriesService invoiceSeriesService,
            ObjectMapper objectMapper) {
        this.snapshotRepository = snapshotRepository;
        this.branchMapRepository = branchMapRepository;
        this.taxCalculationService = taxCalculationService;
        this.invoiceSeriesService = invoiceSeriesService;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public TaxDocumentSnapshotResponse get(Long id) {
        long tenantId = TenantIds.require();
        TaxDocumentSnapshot snap = snapshotRepository.findByTenantIdAndId(tenantId, id)
                .orElseThrow(() -> new NotFoundException("Tax document snapshot not found"));
        return toResponse(snap);
    }

    @Transactional(readOnly = true)
    public List<TaxDocumentSnapshotResponse> list(LocalDate from, LocalDate to, Integer size) {
        long tenantId = TenantIds.require();
        LocalDate start = from != null ? from : LocalDate.now().minusMonths(1);
        LocalDate end = to != null ? to : LocalDate.now();
        int limit = size == null ? 200 : Math.max(1, Math.min(500, size));
        return snapshotRepository
                .findByTenantIdAndDocumentDateBetweenOrderByDocumentDateDescIdDesc(
                        tenantId, start, end, Pageable.ofSize(limit))
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional
    public TaxDocumentSnapshotResponse post(TaxDocumentPostRequest request) {
        long tenantId = TenantIds.require();
        var existing = snapshotRepository.findByTenantIdAndSourceServiceAndSourceTypeAndSourceIdAndDocumentType(
                tenantId,
                request.sourceService(),
                request.sourceType(),
                request.sourceId(),
                request.documentType());
        if (existing.isPresent()) {
            return toResponse(existing.get());
        }

        TaxCalculateResponse tax = taxCalculationService.calculate(request.tax());
        Long sellerRegId = resolveSellerRegistration(request, tenantId);

        String sourceNumber = request.sourceNumber();
        boolean assignNumber = Boolean.TRUE.equals(request.assignInvoiceNumber())
                || request.documentType() == DocumentType.TAX_INVOICE;
        if (assignNumber && sellerRegId != null
                && (sourceNumber == null || sourceNumber.isBlank())) {
            InvoiceNumberResponse inv = invoiceSeriesService.nextNumber(
                    sellerRegId,
                    request.documentDate(),
                    request.invoiceSeriesPrefix());
            sourceNumber = inv.invoiceNumber();
        }

        TaxDocumentSnapshot snap = buildSnapshot(
                tenantId,
                request.sourceService(),
                request.sourceType(),
                request.sourceId(),
                sourceNumber,
                request.documentType(),
                request.documentDate(),
                sellerRegId,
                request.buyerGstin(),
                request.buyerStateCode() != null ? request.buyerStateCode() : request.tax().customerStateCode(),
                request.placeOfSupplyState() != null
                        ? request.placeOfSupplyState()
                        : request.tax().customerStateCode(),
                request.supplyType() != null ? request.supplyType()
                        : (request.buyerGstin() != null && !request.buyerGstin().isBlank()
                                ? SupplyType.B2B
                                : SupplyType.B2C),
                tax,
                request.tax().lines(),
                null);

        snap = snapshotRepository.save(snap);
        return toResponse(snap);
    }

    /**
     * Inward purchase / GRN tax capture for books ITC. Callers (stock-service AP/GRN) post here;
     * {@code supplierGstin} is stored as counterparty {@code buyerGstin}.
     */
    @Transactional
    public TaxDocumentSnapshotResponse postPurchase(PurchaseDocumentPostRequest request) {
        TaxDocumentPostRequest asPost = new TaxDocumentPostRequest(
                request.sourceService(),
                request.sourceType(),
                request.sourceId(),
                request.sourceNumber(),
                DocumentType.PURCHASE_INVOICE,
                request.documentDate(),
                request.shopId(),
                request.sellerGstRegistrationId(),
                request.supplierGstin(),
                request.supplierStateCode(),
                request.placeOfSupplyState() != null ? request.placeOfSupplyState() : request.supplierStateCode(),
                SupplyType.B2B,
                false,
                null,
                request.tax());
        return post(asPost);
    }

    @Transactional
    public TaxDocumentSnapshotResponse postCreditNote(CreditNotePostRequest request) {
        long tenantId = TenantIds.require();
        TaxDocumentSnapshot original = snapshotRepository.findByTenantIdAndId(tenantId, request.originalSnapshotId())
                .orElseThrow(() -> new NotFoundException("Original tax snapshot not found"));

        var existing = snapshotRepository.findByTenantIdAndSourceServiceAndSourceTypeAndSourceIdAndDocumentType(
                tenantId,
                request.sourceService(),
                request.sourceType(),
                request.sourceId(),
                DocumentType.CREDIT_NOTE);
        if (existing.isPresent()) {
            return toResponse(existing.get());
        }

        double returnAmount = request.returnAmount();
        if (returnAmount <= 0) {
            throw new IllegalArgumentException("returnAmount must be positive; stored as negative on credit note");
        }

        double originalTotal = original.getGrandTotal().doubleValue();
        if (Math.abs(originalTotal) < 0.009) {
            throw new IllegalArgumentException("original grand total is zero; cannot scale credit note");
        }
        double ratio = returnAmount / Math.abs(originalTotal);
        if (ratio > 1.0) {
            throw new IllegalArgumentException("returnAmount cannot exceed original grand total");
        }

        ScaledNote scaled = scaleNoteFromOriginal(original, ratio, true);

        TaxDocumentSnapshot snap = buildSnapshot(
                tenantId,
                request.sourceService(),
                request.sourceType(),
                request.sourceId(),
                request.sourceNumber(),
                DocumentType.CREDIT_NOTE,
                request.documentDate(),
                original.getSellerGstRegistrationId(),
                original.getBuyerGstin(),
                original.getBuyerStateCode(),
                original.getPlaceOfSupplyState(),
                original.getSupplyType(),
                scaled.response(),
                scaled.lineRequests(),
                original.getId());
        applyScaledLineTaxes(snap, scaled.lineTaxes());

        snap = snapshotRepository.save(snap);
        return toResponse(snap);
    }

    @Transactional
    public TaxDocumentSnapshotResponse postDebitNote(DebitNotePostRequest request) {
        long tenantId = TenantIds.require();
        TaxDocumentSnapshot original = snapshotRepository.findByTenantIdAndId(tenantId, request.originalSnapshotId())
                .orElseThrow(() -> new NotFoundException("Original tax snapshot not found"));

        var existing = snapshotRepository.findByTenantIdAndSourceServiceAndSourceTypeAndSourceIdAndDocumentType(
                tenantId,
                request.sourceService(),
                request.sourceType(),
                request.sourceId(),
                DocumentType.DEBIT_NOTE);
        if (existing.isPresent()) {
            return toResponse(existing.get());
        }

        double debitAmount = request.debitAmount();
        if (debitAmount <= 0) {
            throw new IllegalArgumentException("debitAmount must be positive");
        }

        double originalTotal = original.getGrandTotal().doubleValue();
        if (Math.abs(originalTotal) < 0.009) {
            throw new IllegalArgumentException("original grand total is zero; cannot scale debit note");
        }
        double ratio = debitAmount / Math.abs(originalTotal);
        if (ratio > 1.0) {
            throw new IllegalArgumentException("debitAmount cannot exceed original grand total");
        }

        ScaledNote scaled = scaleNoteFromOriginal(original, ratio, false);

        TaxDocumentSnapshot snap = buildSnapshot(
                tenantId,
                request.sourceService(),
                request.sourceType(),
                request.sourceId(),
                request.sourceNumber(),
                DocumentType.DEBIT_NOTE,
                request.documentDate(),
                original.getSellerGstRegistrationId(),
                original.getBuyerGstin(),
                original.getBuyerStateCode(),
                original.getPlaceOfSupplyState(),
                original.getSupplyType(),
                scaled.response(),
                scaled.lineRequests(),
                original.getId());
        applyScaledLineTaxes(snap, scaled.lineTaxes());

        snap = snapshotRepository.save(snap);
        return toResponse(snap);
    }

    private static void applyScaledLineTaxes(TaxDocumentSnapshot snap, List<ScaledLineTax> lineTaxes) {
        if (snap.getLines() == null || lineTaxes == null || lineTaxes.isEmpty()) {
            return;
        }
        for (TaxLineSnapshot row : snap.getLines()) {
            for (ScaledLineTax tax : lineTaxes) {
                if (tax.lineNo() == row.getLineNo()) {
                    row.setCgst(bd(tax.cgst()));
                    row.setSgst(bd(tax.sgst()));
                    row.setIgst(bd(tax.igst()));
                    row.setCess(bd(tax.cess()));
                    break;
                }
            }
        }
    }

    /**
     * Ratio-scale header totals and original lines (HSN / qty / rate preserved proportionally).
     * Sign is negative for credit notes, positive for debit notes.
     */
    private ScaledNote scaleNoteFromOriginal(TaxDocumentSnapshot original, double ratio, boolean creditNote) {
        double sign = creditNote ? -1.0 : 1.0;
        List<TaxLineResult> lineResults = new ArrayList<>();
        List<TaxLineRequest> lineRequests = new ArrayList<>();
        List<ScaledLineTax> lineTaxes = new ArrayList<>();
        if (original.getLines() != null) {
            for (TaxLineSnapshot line : original.getLines()) {
                int lineNo = line.getLineNo();
                double taxable = round2(safeBd(line.getTaxableValue()) * ratio * sign);
                double cgst = round2(safeBd(line.getCgst()) * ratio * sign);
                double sgst = round2(safeBd(line.getSgst()) * ratio * sign);
                double igst = round2(safeBd(line.getIgst()) * ratio * sign);
                double cess = round2(safeBd(line.getCess()) * ratio * sign);
                double lineTax = round2(cgst + sgst + igst);
                double lineTotal = round2(safeBd(line.getLineTotal()) * ratio * sign);
                double qty = round2(safeBd(line.getQuantity()) * ratio);
                Double gstPct = line.getGstRatePercent() != null ? line.getGstRatePercent().doubleValue() : null;
                lineResults.add(new TaxLineResult(
                        lineNo,
                        gstPct,
                        taxable,
                        lineTax,
                        lineTotal,
                        line.isTaxInclusive(),
                        cess,
                        null,
                        "SCALED_FROM_ORIGINAL",
                        line.getHsnSac()));
                lineRequests.add(new TaxLineRequest(
                        lineNo,
                        line.getProductId(),
                        line.getHsnSac(),
                        qty,
                        safeBd(line.getUnitPrice()),
                        gstPct,
                        round2(safeBd(line.getDiscount()) * ratio),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        line.isTaxInclusive(),
                        null));
                lineTaxes.add(new ScaledLineTax(lineNo, cgst, sgst, igst, cess));
            }
        }

        TaxCalculateResponse response = new TaxCalculateResponse(
                original.getTotalTax().compareTo(BigDecimal.ZERO) != 0,
                original.getIgst().compareTo(BigDecimal.ZERO) != 0,
                round2(safeBd(original.getSubtotal()) * ratio * sign),
                round2(safeBd(original.getDiscount()) * ratio * sign),
                round2(safeBd(original.getTaxableValue()) * ratio * sign),
                round2(safeBd(original.getTotalTax()) * ratio * sign),
                round2(safeBd(original.getCgst()) * ratio * sign),
                round2(safeBd(original.getSgst()) * ratio * sign),
                round2(safeBd(original.getIgst()) * ratio * sign),
                round2(safeBd(original.getGrandTotal()) * ratio * sign),
                lineResults,
                round2(safeBd(original.getCess()) * ratio * sign),
                0.0,
                original.getBusinessType(),
                List.of());
        return new ScaledNote(response, lineRequests, lineTaxes);
    }

    private record ScaledNote(
            TaxCalculateResponse response,
            List<TaxLineRequest> lineRequests,
            List<ScaledLineTax> lineTaxes) {
    }

    private record ScaledLineTax(int lineNo, double cgst, double sgst, double igst, double cess) {
    }

    private static double safeBd(BigDecimal value) {
        return value == null ? 0.0 : value.doubleValue();
    }

    private Long resolveSellerRegistration(TaxDocumentPostRequest request, long tenantId) {
        if (request.sellerGstRegistrationId() != null) {
            return request.sellerGstRegistrationId();
        }
        if (request.shopId() != null && !request.shopId().isBlank()) {
            return branchMapRepository.findByTenantIdAndShopId(tenantId, request.shopId().trim())
                    .map(m -> m.getGstRegistrationId())
                    .orElse(null);
        }
        return null;
    }

    private TaxDocumentSnapshot buildSnapshot(
            long tenantId,
            String sourceService,
            String sourceType,
            String sourceId,
            String sourceNumber,
            DocumentType documentType,
            LocalDate documentDate,
            Long sellerRegId,
            String buyerGstin,
            String buyerStateCode,
            String placeOfSupply,
            SupplyType supplyType,
            TaxCalculateResponse tax,
            List<TaxLineRequest> lineRequests,
            Long originalSnapshotId) {

        TaxDocumentSnapshot snap = new TaxDocumentSnapshot();
        snap.setTenantId(tenantId);
        snap.setSourceService(sourceService);
        snap.setSourceType(sourceType);
        snap.setSourceId(sourceId);
        snap.setSourceNumber(sourceNumber);
        snap.setDocumentType(documentType);
        snap.setDocumentDate(documentDate);
        snap.setSellerGstRegistrationId(sellerRegId);
        snap.setBuyerGstin(buyerGstin);
        snap.setBuyerStateCode(buyerStateCode);
        snap.setPlaceOfSupplyState(placeOfSupply);
        snap.setSupplyType(supplyType);
        snap.setSubtotal(bd(tax.subtotalAmount()));
        snap.setDiscount(bd(tax.discountAmount()));
        snap.setTaxableValue(bd(tax.taxableAmount()));
        snap.setTotalTax(bd(tax.taxAmount()));
        snap.setCgst(bd(tax.cgstAmount()));
        snap.setSgst(bd(tax.sgstAmount()));
        snap.setIgst(bd(tax.igstAmount()));
        snap.setRoundOff(BigDecimal.ZERO);
        snap.setGrandTotal(bd(tax.totalAmount()));
        snap.setOriginalSnapshotId(originalSnapshotId);

        List<TaxLineSnapshot> lines = new ArrayList<>();
        if (tax.lines() != null && !tax.lines().isEmpty()) {
            boolean interState = tax.interState();
            for (TaxLineResult line : tax.lines()) {
                TaxLineRequest req = findLineRequest(lineRequests, line.lineNo());
                TaxLineSnapshot row = new TaxLineSnapshot();
                row.setTaxDocumentSnapshot(snap);
                row.setLineNo(line.lineNo());
                if (req != null) {
                    row.setProductId(req.productId());
                    row.setHsnSac(req.hsnSac() != null ? req.hsnSac() : line.hsnSac());
                    row.setQuantity(bd(req.quantity()));
                    row.setUnitPrice(bd(req.unitPrice()));
                    row.setDiscount(bd(safe(req.discountAmount())));
                } else {
                    row.setHsnSac(line.hsnSac());
                    row.setQuantity(BigDecimal.ONE);
                    row.setUnitPrice(bd(line.lineTotal()));
                }
                row.setTaxableValue(bd(line.taxableValue()));
                row.setGstRatePercent(line.gstPercentApplied() != null ? bd(line.gstPercentApplied()) : null);
                double half = interState ? 0.0 : line.taxAmount() / 2.0;
                double igstAmt = interState ? line.taxAmount() : 0.0;
                row.setCgst(bd(half));
                row.setSgst(bd(half));
                row.setIgst(bd(igstAmt));
                if (line.cessAmount() != null) {
                    row.setCess(bd(line.cessAmount()));
                }
                row.setLineTotal(bd(line.lineTotal()));
                row.setTaxInclusive(line.taxInclusive());
                lines.add(row);
            }
        }
        snap.setLines(lines);

        try {
            String json = objectMapper.writeValueAsString(tax);
            snap.setTaxSummaryJson(json);
            snap.setSnapshotHash(SnapshotHasher.sha256(json));
        } catch (JsonProcessingException ex) {
            throw new ConflictException("Failed to serialize tax summary");
        }
        return snap;
    }

    private TaxLineRequest findLineRequest(List<TaxLineRequest> requests, int lineNo) {
        if (requests == null) {
            return null;
        }
        return requests.stream().filter(r -> r.lineNo() == lineNo).findFirst().orElse(null);
    }

    private TaxDocumentSnapshotResponse toResponse(TaxDocumentSnapshot snap) {
        List<TaxLineSnapshotResponse> lines = snap.getLines() == null ? List.of()
                : snap.getLines().stream()
                        .map(l -> new TaxLineSnapshotResponse(
                                l.getLineNo(),
                                l.getProductId(),
                                l.getDescription(),
                                l.getHsnSac(),
                                l.getQuantity().doubleValue(),
                                l.getUnitPrice().doubleValue(),
                                l.getDiscount().doubleValue(),
                                l.getTaxableValue().doubleValue(),
                                l.getGstRatePercent() != null ? l.getGstRatePercent().doubleValue() : null,
                                l.getCgst().doubleValue(),
                                l.getSgst().doubleValue(),
                                l.getIgst().doubleValue(),
                                l.getLineTotal().doubleValue(),
                                l.isTaxInclusive()))
                        .toList();
        return new TaxDocumentSnapshotResponse(
                snap.getId(),
                snap.getSourceService(),
                snap.getSourceType(),
                snap.getSourceId(),
                snap.getSourceNumber(),
                snap.getDocumentType(),
                snap.getDocumentDate(),
                snap.getSellerGstRegistrationId(),
                snap.getBuyerGstin(),
                snap.getSupplyType(),
                snap.getSubtotal().doubleValue(),
                snap.getDiscount().doubleValue(),
                snap.getTaxableValue().doubleValue(),
                snap.getTotalTax().doubleValue(),
                snap.getCgst().doubleValue(),
                snap.getSgst().doubleValue(),
                snap.getIgst().doubleValue(),
                snap.getGrandTotal().doubleValue(),
                snap.getSnapshotHash(),
                snap.getOriginalSnapshotId(),
                lines);
    }

    private static BigDecimal bd(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }

    private static double safe(Double value) {
        return value == null ? 0.0 : value;
    }

    private static double round2(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
