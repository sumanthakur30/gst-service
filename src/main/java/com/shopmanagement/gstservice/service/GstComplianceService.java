package com.shopmanagement.gstservice.service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shopmanagement.gstservice.api.GstApi.GstrDocumentRow;
import com.shopmanagement.gstservice.api.GstApi.GstrFilingPackResponse;
import com.shopmanagement.gstservice.api.GstApi.GstrSummaryRequest;
import com.shopmanagement.gstservice.api.GstApi.GstrSummaryResponse;
import com.shopmanagement.gstservice.model.DocumentType;
import com.shopmanagement.gstservice.model.GstRegistration;
import com.shopmanagement.gstservice.model.SupplyType;
import com.shopmanagement.gstservice.model.TaxDocumentSnapshot;
import com.shopmanagement.gstservice.model.TaxLineSnapshot;
import com.shopmanagement.gstservice.repository.GstRegistrationRepository;
import com.shopmanagement.gstservice.repository.TaxDocumentSnapshotRepository;
import com.shopmanagement.gstservice.support.TenantIds;

@Service
public class GstComplianceService {

    /**
     * Honest prep disclaimer — packs are incomplete and must never be treated as filing-ready
     * or as an auto-submit to GSTN.
     */
    static final String FILING_DISCLAIMER =
            "Incomplete GSTR prep pack from tax snapshots — NOT filing-ready and NOT a GSTN "
                    + "portal submission or auto-submit. Validate schema externally; missing major "
                    + "sections; RCM unused; 2A/2B not imported.";

    private static final List<String> INCOMPLETENESS_NOTES = List.of(
            "filingReady=false — prep/aggregation only",
            "GSTR-1 missing b2cl, exp, nil, cdnur, at/atadj, advances, amendments",
            "Multi-rate invoices may collapse to a single inferred rt when lines absent",
            "RCM unsupported — rchrg omitted intentionally (do not treat as rchrg=N)",
            "GSTR-3B ITC is books estimate from PURCHASE_INVOICE snapshots only (no 2B match)",
            "CDNUR not emitted for B2C credit/debit notes",
            "Not GSTN schema-validated; GSP upload acceptance ≠ filed return");

    private static final DateTimeFormatter DOC_DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    private final TaxDocumentSnapshotRepository snapshotRepository;
    private final GstRegistrationRepository registrationRepository;
    private final ObjectMapper objectMapper;

    public GstComplianceService(
            TaxDocumentSnapshotRepository snapshotRepository,
            GstRegistrationRepository registrationRepository,
            ObjectMapper objectMapper) {
        this.snapshotRepository = snapshotRepository;
        this.registrationRepository = registrationRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public GstrSummaryResponse buildGstrSummary(GstrSummaryRequest request) {
        ResolvedPeriod period = resolvePeriod(request);
        List<TaxDocumentSnapshot> snapshots = period.snapshots();

        double taxable = 0;
        double cgst = 0;
        double sgst = 0;
        double igst = 0;
        double cess = 0;
        double itcEligible = 0;
        int outwardCount = 0;
        int inwardCount = 0;
        List<GstrDocumentRow> documents = new ArrayList<>(snapshots.size());
        Map<String, HsnAgg> hsnByCode = new LinkedHashMap<>();

        for (TaxDocumentSnapshot snap : snapshots) {
            documents.add(toDocumentRow(snap));
            if (isInward(snap)) {
                inwardCount++;
                itcEligible += taxTotal(snap);
                continue;
            }
            outwardCount++;
            taxable += safe(snap.getTaxableValue());
            cgst += safe(snap.getCgst());
            sgst += safe(snap.getSgst());
            igst += safe(snap.getIgst());
            cess += safe(snap.getCess());
            accumulateHsn(snap, hsnByCode);
        }

        List<HsnRow> hsnRows = toHsnRows(hsnByCode);
        String gstr1 = toJson(new Gstr1Bucket(outwardCount, round2(taxable), round2(cgst), round2(sgst), round2(igst)));
        String gstr3b = toJson(new Gstr3bBucket(
                round2(taxable),
                round2(cgst + sgst + igst),
                round2(cess),
                round2(itcEligible)));
        String hsn = toJson(new HsnSummary(hsnRows.size(), hsnRows));

        return new GstrSummaryResponse(
                request.fromDate(),
                request.toDate(),
                round2(taxable),
                round2(cgst),
                round2(sgst),
                round2(igst),
                round2(cess),
                snapshots.size(),
                gstr1,
                gstr3b,
                hsn,
                documents,
                false,
                FILING_DISCLAIMER,
                INCOMPLETENESS_NOTES,
                round2(itcEligible),
                outwardCount,
                inwardCount,
                period.gstRegistrationId());
    }

    @Transactional(readOnly = true)
    public com.shopmanagement.gstservice.api.GstApi.GstrReconResponse buildThinRecon(
            com.shopmanagement.gstservice.api.GstApi.GstrReconRequest request) {
        GstrSummaryRequest summaryReq = new GstrSummaryRequest(
                request.fromDate(), request.toDate(), request.gstRegistrationId());
        GstrSummaryResponse books = buildGstrSummary(summaryReq);
        double booksTax = round2(books.cgst() + books.sgst() + books.igst());
        double booksTaxable = books.taxableValue();
        double itcFromPurchases = books.itcEligibleFromPurchases();
        Double itcOverride = request.itcBooksEstimate();
        double itcBooks = itcOverride != null ? itcOverride : itcFromPurchases;

        List<com.shopmanagement.gstservice.api.GstApi.GstrReconLine> lines = new ArrayList<>();
        lines.add(line("GSTR-1 taxable (outward)", booksTaxable, request.portalGstr1Taxable(),
                "Books from outward tax snapshots only (excludes PURCHASE_INVOICE)"));
        lines.add(line("GSTR-1 output tax", booksTax, request.portalGstr1Tax(),
                "CGST+SGST+IGST on outward supplies"));
        lines.add(line("GSTR-3B tax liability", booksTax, request.portal3bLiability(),
                "Simplified books liability proxy — incomplete 3B"));
        lines.add(line(
                "ITC available",
                itcBooks,
                request.portalItcAvailable(),
                itcOverride != null
                        ? "Caller override itcBooksEstimate (purchases snapshot ITC was "
                                + round2(itcFromPurchases) + ")"
                        : "Books ITC from PURCHASE_INVOICE snapshots — not 2A/2B matched"));

        return new com.shopmanagement.gstservice.api.GstApi.GstrReconResponse(
                request.fromDate(),
                request.toDate(),
                booksTaxable,
                booksTax,
                books.documentCount(),
                itcOverride != null ? itcOverride : itcFromPurchases,
                lines,
                "Thin recon: portal columns are manual stubs until 2A/2B/GSP import. "
                        + "Not a GSTN filing. filingReady=false.",
                false,
                itcFromPurchases);
    }

    private static com.shopmanagement.gstservice.api.GstApi.GstrReconLine line(
            String metric, double books, Double portal, String note) {
        Double diff = portal == null ? null : round2(books - portal);
        return new com.shopmanagement.gstservice.api.GstApi.GstrReconLine(metric, round2(books), portal, diff, note);
    }

    @Transactional(readOnly = true)
    public GstrFilingPackResponse buildGstrFilingPack(GstrSummaryRequest request) {
        ResolvedPeriod period = resolvePeriod(request);
        List<TaxDocumentSnapshot> snapshots = period.snapshots();
        String returnPeriod = String.format(
                Locale.ROOT, "%02d%04d", request.toDate().getMonthValue(), request.toDate().getYear());
        String gstin = period.gstin() != null ? period.gstin() : "";

        Map<String, List<Map<String, Object>>> b2bByCtin = new LinkedHashMap<>();
        List<Map<String, Object>> b2cs = new ArrayList<>();
        Map<String, List<Map<String, Object>>> cdnrByCtin = new LinkedHashMap<>();
        Map<String, HsnAgg> hsnByCode = new LinkedHashMap<>();
        int taxInvoiceCount = 0;
        int creditNoteCount = 0;
        int debitNoteCount = 0;
        int purchaseCount = 0;

        double taxable = 0;
        double cgst = 0;
        double sgst = 0;
        double igst = 0;
        double cess = 0;
        double itcIgst = 0;
        double itcCgst = 0;
        double itcSgst = 0;
        double itcCess = 0;

        for (TaxDocumentSnapshot snap : snapshots) {
            if (isInward(snap)) {
                purchaseCount++;
                itcIgst += safe(snap.getIgst());
                itcCgst += safe(snap.getCgst());
                itcSgst += safe(snap.getSgst());
                itcCess += safe(snap.getCess());
                continue;
            }

            taxable += safe(snap.getTaxableValue());
            cgst += safe(snap.getCgst());
            sgst += safe(snap.getSgst());
            igst += safe(snap.getIgst());
            cess += safe(snap.getCess());
            accumulateHsn(snap, hsnByCode);

            DocumentType docType = snap.getDocumentType();
            if (docType == DocumentType.CREDIT_NOTE || docType == DocumentType.DEBIT_NOTE) {
                if (docType == DocumentType.CREDIT_NOTE) {
                    creditNoteCount++;
                } else {
                    debitNoteCount++;
                }
                String ctin = normalizeGstin(snap.getBuyerGstin());
                if (ctin == null) {
                    continue;
                }
                cdnrByCtin.computeIfAbsent(ctin, k -> new ArrayList<>()).add(cdnrInvoice(snap, docType));
                continue;
            }

            if (docType == DocumentType.TAX_INVOICE
                    || docType == DocumentType.BILL_OF_SUPPLY
                    || docType == DocumentType.SALES_RECEIPT
                    || docType == null) {
                taxInvoiceCount++;
                if (snap.getSupplyType() == SupplyType.B2B && normalizeGstin(snap.getBuyerGstin()) != null) {
                    String ctin = normalizeGstin(snap.getBuyerGstin());
                    b2bByCtin.computeIfAbsent(ctin, k -> new ArrayList<>()).add(b2bInvoice(snap));
                } else {
                    b2cs.add(b2csRow(snap));
                }
            }
        }

        List<Map<String, Object>> b2b = new ArrayList<>();
        for (Map.Entry<String, List<Map<String, Object>>> e : b2bByCtin.entrySet()) {
            Map<String, Object> party = new LinkedHashMap<>();
            party.put("ctin", e.getKey());
            party.put("inv", e.getValue());
            b2b.add(party);
        }

        List<Map<String, Object>> cdnr = new ArrayList<>();
        for (Map.Entry<String, List<Map<String, Object>>> e : cdnrByCtin.entrySet()) {
            Map<String, Object> party = new LinkedHashMap<>();
            party.put("ctin", e.getKey());
            party.put("nt", e.getValue());
            cdnr.add(party);
        }

        List<Map<String, Object>> hsnData = new ArrayList<>();
        for (HsnRow row : toHsnRows(hsnByCode)) {
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("hsn_sc", "UNCLASSIFIED".equals(row.hsnSac()) ? "" : row.hsnSac());
            h.put("desc", "");
            h.put("uqc", "NOS");
            h.put("qty", row.quantity());
            h.put("rt", row.gstRatePercent() != null ? row.gstRatePercent() : 0);
            h.put("txval", row.taxableValue());
            h.put("iamt", row.igst());
            h.put("camt", row.cgst());
            h.put("samt", row.sgst());
            h.put("csamt", row.cess());
            hsnData.add(h);
        }

        Map<String, Object> docIssue = new LinkedHashMap<>();
        List<Map<String, Object>> docDetails = new ArrayList<>();
        docDetails.add(docStat("Invoices for outward supply", taxInvoiceCount));
        docDetails.add(docStat("Credit Note", creditNoteCount));
        docDetails.add(docStat("Debit Note", debitNoteCount));
        docIssue.put("doc_det", docDetails);

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("source", "sugamflow");
        meta.put("fromDate", request.fromDate().toString());
        meta.put("toDate", request.toDate().toString());
        meta.put("documentCount", snapshots.size());
        meta.put("outwardDocumentCount", taxInvoiceCount + creditNoteCount + debitNoteCount);
        meta.put("inwardPurchaseCount", purchaseCount);
        meta.put("gstRegistrationId", period.gstRegistrationId());
        meta.put("filingReady", false);
        meta.put("disclaimer", FILING_DISCLAIMER);
        meta.put("incompletenessNotes", INCOMPLETENESS_NOTES);
        Map<String, Object> rcmMeta = new LinkedHashMap<>();
        rcmMeta.put("supported", false);
        rcmMeta.put("note",
                "Reverse charge liability is not implemented. Field rchrg is omitted so packs "
                        + "do not pretend rchrg=N completeness.");
        meta.put("rcm", rcmMeta);

        Map<String, Object> gstr1 = new LinkedHashMap<>();
        gstr1.put("gstin", gstin);
        gstr1.put("fp", returnPeriod);
        gstr1.put("gt", 0);
        gstr1.put("cur_gt", round2(taxable));
        gstr1.put("b2b", b2b);
        gstr1.put("b2cs", b2cs);
        gstr1.put("cdnr", cdnr);
        Map<String, Object> hsn = new LinkedHashMap<>();
        hsn.put("data", hsnData);
        gstr1.put("hsn", hsn);
        gstr1.put("doc_issue", docIssue);
        gstr1.put("meta", meta);

        Map<String, Object> osupDet = new LinkedHashMap<>();
        osupDet.put("txval", round2(taxable));
        osupDet.put("iamt", round2(igst));
        osupDet.put("camt", round2(cgst));
        osupDet.put("samt", round2(sgst));
        osupDet.put("csamt", round2(cess));
        Map<String, Object> supDetails = new LinkedHashMap<>();
        // Only outward supplies section — incomplete 3B deliberately.
        supDetails.put("osup_det", osupDet);

        Map<String, Object> itcOth = new LinkedHashMap<>();
        itcOth.put("ty", "OTH");
        itcOth.put("iamt", round2(itcIgst));
        itcOth.put("camt", round2(itcCgst));
        itcOth.put("samt", round2(itcSgst));
        itcOth.put("csamt", round2(itcCess));
        Map<String, Object> itcElg = new LinkedHashMap<>();
        itcElg.put("itc_avl", List.of(itcOth));
        itcElg.put("note", "Books ITC from PURCHASE_INVOICE only — not 2B matched; incomplete table 4");

        Map<String, Object> gstr3b = new LinkedHashMap<>();
        gstr3b.put("gstin", gstin);
        gstr3b.put("ret_period", returnPeriod);
        gstr3b.put("sup_details", supDetails);
        gstr3b.put("itc_elg", itcElg);
        gstr3b.put("meta", meta);

        double itcEligible = round2(itcIgst + itcCgst + itcSgst + itcCess);
        return new GstrFilingPackResponse(
                request.fromDate(),
                request.toDate(),
                returnPeriod,
                snapshots.size(),
                toJson(gstr1),
                toJson(gstr3b),
                FILING_DISCLAIMER,
                false,
                INCOMPLETENESS_NOTES,
                gstin,
                itcEligible,
                period.gstRegistrationId());
    }

    private ResolvedPeriod resolvePeriod(GstrSummaryRequest request) {
        long tenantId = TenantIds.require();
        List<GstRegistration> active = registrationRepository.findByTenantIdAndActiveTrueOrderByLegalNameAsc(tenantId);
        Long requestedRegId = request.gstRegistrationId();
        Long regId = requestedRegId;
        String gstin = null;

        if (requestedRegId != null) {
            GstRegistration reg = registrationRepository.findByTenantIdAndId(tenantId, requestedRegId)
                    .orElseThrow(() -> new IllegalArgumentException(
                            "gstRegistrationId " + requestedRegId + " not found for tenant"));
            gstin = reg.getGstin();
        } else if (active.size() > 1) {
            throw new IllegalArgumentException(
                    "Multiple active GST registrations for this tenant. Pass gstRegistrationId "
                            + "on GSTR requests — single-registration limitation otherwise. "
                            + "Active registration ids: "
                            + active.stream().map(r -> String.valueOf(r.getId())).reduce((a, b) -> a + "," + b)
                                    .orElse(""));
        } else if (active.size() == 1) {
            regId = active.get(0).getId();
            gstin = active.get(0).getGstin();
        }

        List<TaxDocumentSnapshot> snapshots;
        if (regId != null) {
            snapshots = snapshotRepository
                    .findByTenantIdAndSellerGstRegistrationIdAndDocumentDateBetweenOrderByDocumentDateDescIdDesc(
                            tenantId, regId, request.fromDate(), request.toDate());
        } else {
            // Zero registrations: still allow period load (legacy snapshots without seller reg).
            snapshots = snapshotRepository.findByTenantIdAndDocumentDateBetweenOrderByDocumentDateDescIdDesc(
                    tenantId, request.fromDate(), request.toDate());
        }
        return new ResolvedPeriod(snapshots, regId, gstin);
    }

    private static GstrDocumentRow toDocumentRow(TaxDocumentSnapshot snap) {
        return new GstrDocumentRow(
                snap.getId(),
                snap.getSourceNumber(),
                snap.getDocumentDate(),
                snap.getDocumentType() != null ? snap.getDocumentType().name() : null,
                snap.getSupplyType() != null ? snap.getSupplyType().name() : null,
                snap.getBuyerGstin(),
                safe(snap.getTaxableValue()),
                safe(snap.getCgst()),
                safe(snap.getSgst()),
                safe(snap.getIgst()),
                safe(snap.getCess()),
                safe(snap.getGrandTotal()));
    }

    private static boolean isInward(TaxDocumentSnapshot snap) {
        return snap.getDocumentType() == DocumentType.PURCHASE_INVOICE;
    }

    private static double taxTotal(TaxDocumentSnapshot snap) {
        return safe(snap.getCgst()) + safe(snap.getSgst()) + safe(snap.getIgst()) + safe(snap.getCess());
    }

    private static void accumulateHsn(TaxDocumentSnapshot snap, Map<String, HsnAgg> hsnByCode) {
        if (snap.getLines() == null) {
            return;
        }
        for (TaxLineSnapshot line : snap.getLines()) {
            String hsn = normalizeHsn(line.getHsnSac());
            HsnAgg agg = hsnByCode.computeIfAbsent(hsn, HsnAgg::new);
            agg.lineCount += 1;
            agg.quantity += safe(line.getQuantity());
            agg.taxableValue += safe(line.getTaxableValue());
            agg.cgst += safe(line.getCgst());
            agg.sgst += safe(line.getSgst());
            agg.igst += safe(line.getIgst());
            agg.cess += safe(line.getCess());
            if (line.getGstRatePercent() != null) {
                agg.gstRatePercent = line.getGstRatePercent().doubleValue();
            }
        }
    }

    private static List<HsnRow> toHsnRows(Map<String, HsnAgg> hsnByCode) {
        return hsnByCode.values().stream()
                .sorted(Comparator.comparing((HsnAgg a) -> a.taxableValue).reversed())
                .map(a -> new HsnRow(
                        a.hsnSac,
                        a.gstRatePercent,
                        round2(a.quantity),
                        round2(a.taxableValue),
                        round2(a.cgst),
                        round2(a.sgst),
                        round2(a.igst),
                        round2(a.cess),
                        a.lineCount))
                .toList();
    }

    private static Map<String, Object> b2bInvoice(TaxDocumentSnapshot snap) {
        Map<String, Object> inv = new LinkedHashMap<>();
        inv.put("inum", blankToDash(snap.getSourceNumber()));
        inv.put("idt", formatDocDate(snap.getDocumentDate()));
        inv.put("val", round2(safe(snap.getGrandTotal())));
        inv.put("pos", blankToDash(snap.getPlaceOfSupplyState() != null
                ? snap.getPlaceOfSupplyState()
                : snap.getBuyerStateCode()));
        // RCM unused — omit rchrg rather than hard-coding "N".
        inv.put("inv_typ", "R");
        inv.put("itms", invoiceItems(snap));
        return inv;
    }

    private static Map<String, Object> b2csRow(TaxDocumentSnapshot snap) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("sply_ty", snap.getIgst() != null && snap.getIgst().doubleValue() > 0.009 ? "INTER" : "INTRA");
        row.put("pos", blankToDash(snap.getPlaceOfSupplyState() != null
                ? snap.getPlaceOfSupplyState()
                : snap.getBuyerStateCode()));
        row.put("typ", "OE");
        row.put("rt", inferRate(snap));
        row.put("txval", round2(safe(snap.getTaxableValue())));
        row.put("iamt", round2(safe(snap.getIgst())));
        row.put("camt", round2(safe(snap.getCgst())));
        row.put("samt", round2(safe(snap.getSgst())));
        row.put("csamt", round2(safe(snap.getCess())));
        return row;
    }

    private static Map<String, Object> cdnrInvoice(TaxDocumentSnapshot snap, DocumentType docType) {
        Map<String, Object> nt = new LinkedHashMap<>();
        nt.put("ntty", docType == DocumentType.CREDIT_NOTE ? "C" : "D");
        nt.put("nt_num", blankToDash(snap.getSourceNumber()));
        nt.put("nt_dt", formatDocDate(snap.getDocumentDate()));
        nt.put("val", round2(safe(snap.getGrandTotal())));
        nt.put("pos", blankToDash(snap.getPlaceOfSupplyState() != null
                ? snap.getPlaceOfSupplyState()
                : snap.getBuyerStateCode()));
        // RCM unused — omit rchrg.
        nt.put("inv_typ", "R");
        nt.put("itms", invoiceItems(snap));
        return nt;
    }

    /** Prefer line-level items when present; otherwise one header-scaled item. */
    private static List<Map<String, Object>> invoiceItems(TaxDocumentSnapshot snap) {
        if (snap.getLines() != null && !snap.getLines().isEmpty()) {
            List<Map<String, Object>> items = new ArrayList<>();
            int num = 1;
            for (TaxLineSnapshot line : snap.getLines()) {
                Map<String, Object> det = new LinkedHashMap<>();
                det.put("rt", line.getGstRatePercent() != null
                        ? round2(line.getGstRatePercent().doubleValue())
                        : inferRateFromLine(line));
                det.put("txval", round2(safe(line.getTaxableValue())));
                det.put("iamt", round2(safe(line.getIgst())));
                det.put("camt", round2(safe(line.getCgst())));
                det.put("samt", round2(safe(line.getSgst())));
                det.put("csamt", round2(safe(line.getCess())));
                items.add(Map.of("num", num++, "itm_det", det));
            }
            return items;
        }
        return List.of(Map.of("num", 1, "itm_det", itemDet(snap)));
    }

    private static Map<String, Object> itemDet(TaxDocumentSnapshot snap) {
        Map<String, Object> det = new LinkedHashMap<>();
        det.put("rt", inferRate(snap));
        det.put("txval", round2(safe(snap.getTaxableValue())));
        det.put("iamt", round2(safe(snap.getIgst())));
        det.put("camt", round2(safe(snap.getCgst())));
        det.put("samt", round2(safe(snap.getSgst())));
        det.put("csamt", round2(safe(snap.getCess())));
        return det;
    }

    private static Map<String, Object> docStat(String docName, int count) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("doc_num", 1);
        row.put("doc_typ", docName);
        row.put("docs", List.of(Map.of(
                "num", 1,
                "from", "1",
                "to", String.valueOf(Math.max(count, 0)),
                "totnum", count,
                "cancel", 0,
                "net_issue", count)));
        return row;
    }

    private static double inferRate(TaxDocumentSnapshot snap) {
        double taxable = safe(snap.getTaxableValue());
        if (Math.abs(taxable) < 0.009) {
            return 0;
        }
        double tax = safe(snap.getCgst()) + safe(snap.getSgst()) + safe(snap.getIgst());
        return round2((Math.abs(tax) / Math.abs(taxable)) * 100.0);
    }

    private static double inferRateFromLine(TaxLineSnapshot line) {
        double taxable = safe(line.getTaxableValue());
        if (Math.abs(taxable) < 0.009) {
            return 0;
        }
        double tax = safe(line.getCgst()) + safe(line.getSgst()) + safe(line.getIgst());
        return round2((Math.abs(tax) / Math.abs(taxable)) * 100.0);
    }

    private static String formatDocDate(LocalDate date) {
        return date != null ? date.format(DOC_DATE) : "";
    }

    private static String normalizeGstin(String gstin) {
        if (gstin == null || gstin.isBlank()) {
            return null;
        }
        String g = gstin.trim().toUpperCase(Locale.ROOT);
        return g.length() >= 15 ? g : null;
    }

    private static String blankToDash(String value) {
        return value == null || value.isBlank() ? "" : value.trim();
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }

    private static String normalizeHsn(String hsn) {
        if (hsn == null || hsn.isBlank()) {
            return "UNCLASSIFIED";
        }
        return hsn.trim().toUpperCase(Locale.ROOT);
    }

    private static double safe(java.math.BigDecimal value) {
        return value == null ? 0.0 : value.doubleValue();
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record ResolvedPeriod(List<TaxDocumentSnapshot> snapshots, Long gstRegistrationId, String gstin) {
    }

    private record Gstr1Bucket(int documentCount, double taxableValue, double cgst, double sgst, double igst) {
    }

    private record Gstr3bBucket(double taxableValue, double totalTax, double cess, double itcEligible) {
    }

    private record HsnSummary(int lineCountHint, List<HsnRow> rows) {
    }

    private record HsnRow(
            String hsnSac,
            Double gstRatePercent,
            double quantity,
            double taxableValue,
            double cgst,
            double sgst,
            double igst,
            double cess,
            int lineCount) {
    }

    private static final class HsnAgg {
        private final String hsnSac;
        private int lineCount;
        private double quantity;
        private double taxableValue;
        private double cgst;
        private double sgst;
        private double igst;
        private double cess;
        private Double gstRatePercent;

        private HsnAgg(String hsnSac) {
            this.hsnSac = hsnSac;
        }
    }
}
