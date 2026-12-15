package com.shopmanagement.gstservice.model;

public enum DocumentType {
    TAX_INVOICE,
    BILL_OF_SUPPLY,
    CREDIT_NOTE,
    DEBIT_NOTE,
    SALES_RECEIPT,
    /** Inward purchase / GRN tax capture for books ITC (not an outward supply). */
    PURCHASE_INVOICE
}
