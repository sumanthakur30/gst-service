package com.shopmanagement.gstservice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class Phase7InwardHonestyIntegrationTest {

    private static final String TENANT = "701";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void purchaseFeedsItc_andPackIsNotFilingReady() throws Exception {
        long regId = createRegistration(TENANT, "29AABCU9603R1ZM", "Phase7 Pharma");

        mockMvc.perform(post("/api/v1/gst/documents/purchase")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "sourceService": "stock-service",
                                  "sourceType": "GRN",
                                  "sourceId": "grn-701-1",
                                  "sourceNumber": "GRN/1",
                                  "documentDate": "2026-05-10",
                                  "sellerGstRegistrationId": %d,
                                  "supplierGstin": "29AADCB1314N1Z0",
                                  "supplierStateCode": "29",
                                  "tax": {
                                    "applyGst": true,
                                    "sellerStateCode": "29",
                                    "customerStateCode": "29",
                                    "lines": [
                                      {"lineNo":1,"quantity":2,"unitPrice":100,"gstPercent":18,"hsnSac":"3004"}
                                    ]
                                  }
                                }
                                """.formatted(regId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documentType").value("PURCHASE_INVOICE"))
                .andExpect(jsonPath("$.buyerGstin").value("29AADCB1314N1Z0"))
                .andExpect(jsonPath("$.lines[0].hsnSac").value("3004"));

        mockMvc.perform(post("/api/v1/gst/documents/post")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "sourceService": "order-service",
                                  "sourceType": "ORDER",
                                  "sourceId": "sale-701-1",
                                  "sourceNumber": "INV/1",
                                  "documentType": "TAX_INVOICE",
                                  "documentDate": "2026-05-12",
                                  "sellerGstRegistrationId": %d,
                                  "buyerGstin": "29AAAAA0000A1Z5",
                                  "assignInvoiceNumber": false,
                                  "tax": {
                                    "applyGst": true,
                                    "sellerStateCode": "29",
                                    "customerStateCode": "29",
                                    "lines": [
                                      {"lineNo":1,"quantity":1,"unitPrice":118,"gstPercent":18,"hsnSac":"3004"}
                                    ]
                                  }
                                }
                                """.formatted(regId)))
                .andExpect(status().isOk());

        MvcResult packResult = mockMvc.perform(post("/api/v1/gst/compliance/gstr-filing-pack")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "fromDate": "2026-05-01",
                                  "toDate": "2026-05-31",
                                  "gstRegistrationId": %d
                                }
                                """.formatted(regId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filingReady").value(false))
                .andExpect(jsonPath("$.disclaimer").value(org.hamcrest.Matchers.containsString("NOT filing-ready")))
                .andExpect(jsonPath("$.gstin").value("29AABCU9603R1ZM"))
                .andExpect(jsonPath("$.itcEligibleFromPurchases").value(org.hamcrest.Matchers.greaterThan(0.0)))
                .andReturn();

        JsonNode pack = objectMapper.readTree(packResult.getResponse().getContentAsString());
        JsonNode gstr1 = objectMapper.readTree(pack.get("gstr1FilingJson").asText());
        JsonNode gstr3b = objectMapper.readTree(pack.get("gstr3bFilingJson").asText());
        assertThat(gstr1.path("gstin").asText()).isEqualTo("29AABCU9603R1ZM");
        assertThat(gstr1.path("meta").path("filingReady").asBoolean()).isFalse();
        assertThat(gstr1.path("meta").path("rcm").path("supported").asBoolean()).isFalse();
        assertThat(gstr1.toString()).doesNotContain("\"rchrg\"");
        assertThat(gstr3b.path("itc_elg").path("itc_avl").isArray()).isTrue();
        assertThat(gstr3b.path("itc_elg").path("itc_avl").get(0).path("camt").asDouble()
                + gstr3b.path("itc_elg").path("itc_avl").get(0).path("samt").asDouble())
                .isGreaterThan(0.0);

        mockMvc.perform(post("/api/v1/gst/compliance/gstr-summary")
                        .header("X-Tenant-Id", TENANT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "fromDate": "2026-05-01",
                                  "toDate": "2026-05-31",
                                  "gstRegistrationId": %d
                                }
                                """.formatted(regId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filingReady").value(false))
                .andExpect(jsonPath("$.inwardDocumentCount").value(1))
                .andExpect(jsonPath("$.outwardDocumentCount").value(1))
                .andExpect(jsonPath("$.itcEligibleFromPurchases").value(org.hamcrest.Matchers.greaterThan(0.0)));
    }

    @Test
    void creditNote_preservesScaledLinesWithHsn() throws Exception {
        String tenant = "702";
        long regId = createRegistration(tenant, "27AABCU9603R1Z5", "CN Test Co");

        MvcResult original = mockMvc.perform(post("/api/v1/gst/documents/post")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "sourceService": "order-service",
                                  "sourceType": "ORDER",
                                  "sourceId": "sale-702-1",
                                  "sourceNumber": "INV/702",
                                  "documentType": "TAX_INVOICE",
                                  "documentDate": "2026-06-01",
                                  "sellerGstRegistrationId": %d,
                                  "buyerGstin": "27AAAAA0000A1Z5",
                                  "assignInvoiceNumber": false,
                                  "tax": {
                                    "applyGst": true,
                                    "sellerStateCode": "27",
                                    "customerStateCode": "27",
                                    "lines": [
                                      {"lineNo":1,"quantity":2,"unitPrice":100,"gstPercent":12,"hsnSac":"2106"},
                                      {"lineNo":2,"quantity":1,"unitPrice":200,"gstPercent":18,"hsnSac":"3004"}
                                    ]
                                  }
                                }
                                """.formatted(regId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines.length()").value(2))
                .andReturn();

        long snapId = objectMapper.readTree(original.getResponse().getContentAsString()).get("id").asLong();
        double grandTotal = objectMapper.readTree(original.getResponse().getContentAsString())
                .get("grandTotal").asDouble();

        mockMvc.perform(post("/api/v1/gst/documents/credit-note")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "originalSnapshotId": %d,
                                  "sourceService": "order-service",
                                  "sourceType": "RETURN",
                                  "sourceId": "ret-702-1",
                                  "sourceNumber": "CN/702",
                                  "documentDate": "2026-06-05",
                                  "returnAmount": %s,
                                  "reason": "partial return"
                                }
                                """.formatted(snapId, grandTotal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documentType").value("CREDIT_NOTE"))
                .andExpect(jsonPath("$.lines.length()").value(2))
                .andExpect(jsonPath("$.lines[0].hsnSac").value("2106"))
                .andExpect(jsonPath("$.lines[1].hsnSac").value("3004"))
                .andExpect(jsonPath("$.taxableValue").value(org.hamcrest.Matchers.lessThan(0.0)));
    }

    @Test
    void multiGstin_requiresRegistrationId() throws Exception {
        String tenant = "703";
        createRegistration(tenant, "29AABCU9603R1ZM", "Reg One");
        createRegistration(tenant, "27AABCU9603R1Z5", "Reg Two");

        mockMvc.perform(post("/api/v1/gst/compliance/gstr-summary")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "fromDate": "2026-05-01",
                                  "toDate": "2026-05-31"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("gstRegistrationId")));
    }

    @Test
    void reverseCharge_emitsUnusedWarning() throws Exception {
        mockMvc.perform(post("/api/v1/gst/tax/calculate")
                        .header("X-Tenant-Id", "704")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "applyGst": true,
                                  "sellerStateCode": "29",
                                  "customerStateCode": "29",
                                  "businessType": "DISTRIBUTOR",
                                  "reverseCharge": true,
                                  "lines": [
                                    {"lineNo":1,"quantity":1,"unitPrice":100,"gstPercent":18}
                                  ]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.validationWarnings[0]")
                        .value(org.hamcrest.Matchers.containsString("Reverse charge flag is accepted but unused")));
    }

    private long createRegistration(String tenant, String gstin, String name) throws Exception {
        MvcResult created = mockMvc.perform(post("/api/v1/gst/registrations")
                        .header("X-Tenant-Id", tenant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "legalName": "%s",
                                  "gstin": "%s",
                                  "stateCode": "%s",
                                  "registrationType": "REGULAR"
                                }
                                """.formatted(name, gstin, gstin.substring(0, 2))))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asLong();
    }
}
